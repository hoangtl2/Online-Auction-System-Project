package com.auction.server;

import com.auction.exception.AuctionException;
import com.auction.exception.AuthenticationException;
import com.auction.exception.InsufficientBalanceException;
import com.auction.model.*;
import com.auction.protocol.*;
import com.auction.strategy.BidContext;
import com.auction.strategy.ManualBidStrategy;
import com.auction.utils.AuctionManager;
import com.auction.utils.UserManager;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.Socket;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;

/**
 * ClientHandler — xử lý tất cả request từ một client cụ thể.
 *
 * FIXES THỰC HIỆN:
 * 1. CREATE_AUCTION: trả về List<Auction> thay vì single Auction — client tự renderInventory
 * 2. APPROVE_AUCTION: auto-LIVE nếu startTime <= now, còn lại set APPROVED + lên scheduler
 *    Trả về List<Auction> thay vì single Auction.
 *    Trigger scheduleAutoClose() sau khi approve để auction tự kết thúc đúng giờ.
 * 3. REJECT_AUCTION: set REJECTED thay vì CANCELED — seller thấy đúng status.
 *    Trả về List<Auction>.
 * 4. PLACE_BID: trigger settleAuction() khi thời gian kết thúc
 * 5. Toàn bộ broadcast dùng List<Auction> để client filter nhất quán.
 */
public class ClientHandler implements Runnable {

    private final Socket socket;
    private ObjectOutputStream out;
    private ObjectInputStream in;
    private volatile User authenticatedUser;
    private long sessionVersion;

    public ClientHandler(Socket socket) {
        this.socket = socket;
    }

    @Override
    public void run() {
        try {
            // LƯU Ý SỐNG CÒN: Khởi tạo OutputStream trước để tránh Deadlock
            out = new ObjectOutputStream(socket.getOutputStream());
            out.flush();
            in = new ObjectInputStream(socket.getInputStream());
            SerializationFilter.apply(in);

            while (true) {
                try {
                    Request request = (Request) in.readObject();
                    Response response = processRequest(request);
                    if (response != null) {
                        sendResponse(response);
                    }
                } catch (ClassNotFoundException e) {
                    System.err.println("⚠️ Không hiểu định dạng gói tin từ Client: " + socket.getInetAddress());
                }
            }

        } catch (java.io.EOFException | java.net.SocketException e) {
            System.out.println("🔌 Client " + socket.getInetAddress() + " đã ngắt kết nối.");
        } catch (IOException e) {
            System.out.println("⚠️ Lỗi luồng mạng với Client " + socket.getInetAddress() + ": " + e.getMessage());
        } finally {
            closeConnections();
        }
    }

    public synchronized void sendResponse(Response response) {
        if (out != null) {
            try {
                out.reset();
                out.writeObject(response);
                out.flush();
            } catch (IOException e) {
                System.err.println("❌ Lỗi khi gửi dữ liệu cho client: " + e.getMessage());
            }
        }
    }

    private boolean hasActiveSession(User user) {
        return user != null && !user.isBanned() && sessionVersion == user.getSessionVersion();
    }

    private synchronized void bindSession(User user) {
        sessionVersion = user == null ? 0 : user.getSessionVersion();
        authenticatedUser = user;
    }

    synchronized void sendToUser(String recipientId, Response response) {
        User user = authenticatedUser;
        if (user == null || !user.getId().equals(recipientId)) return;
        if (hasActiveSession(user) || ("FORCE_LOGOUT|" + user.getUserName()).equals(response.getMessage())) {
            sendResponse(response);
        }
    }

    synchronized void sendAuctionUpdate(List<AuctionView> auctions, String message) {
        User user = authenticatedUser;
        if (hasActiveSession(user)) sendResponse(visibleAuctions(auctions, message, user));
    }

    private Response visibleAuctions(List<AuctionView> auctions, String message, User viewer) {
        return new Response(StatusType.SUCCESS, message, auctions.stream().filter(a -> a.visibleTo(viewer)).toList());
    }

    private Response auctionList(String message, List<Auction> auctions, User viewer) {
        return visibleAuctions(auctions.stream().map(AuctionView::of).toList(), message, viewer);
    }

    private Response userList(String message) {
        return new Response(StatusType.SUCCESS, message, UserManager.getInstance().getAllUsers().stream()
                .map(AccountSummary::of).toList());
    }

    private boolean canPerform(User user, ActionType action) {
        return switch (action) {
            case GET_USER_LIST, BAN_USER, APPROVE_AUCTION, REJECT_AUCTION -> user instanceof Admin;
            case CREATE_AUCTION -> user instanceof Seller;
            case CANCEL_AUCTION -> user instanceof Seller || user instanceof Admin;
            case PLACE_BID, SET_AUTOBID -> user instanceof Bidder;
            case DEPOSIT, WITHDRAW -> user instanceof Bidder || user instanceof Seller;
            case GET_AUCTION_LIST, UPDATE_PROFILE -> true;
            default -> false;
        };
    }

    private Response forbidden() {
        return new Response(StatusType.ERROR, "Bạn không có quyền thực hiện thao tác này.", null);
    }

    private Map<Bidder, Double> snapshotParticipantBalances(Auction auction, Bidder extra) {
        Map<Bidder, Double> balances = new HashMap<>();
        if (extra != null) balances.put(extra, extra.getBalance());
        Bidder leader = auction.getHighestBidder();
        if (leader != null) balances.put(leader, leader.getBalance());
        for (AutoBidRule rule : auction.getAutoBidRules()) {
            if (rule.isActive()) {
                Bidder bidder = rule.getBidder();
                balances.put(bidder, bidder.getBalance());
            }
        }
        return balances;
    }

    private void notifyChangedBalances(Map<Bidder, Double> before, Bidder exclude) {
        before.forEach((bidder, oldBalance) -> {
            double balance = bidder.getBalance();
            if (bidder != exclude && Double.compare(balance, oldBalance) != 0) {
                ServerApp.sendToUser(bidder.getId(), new Response(StatusType.SUCCESS,
                        "BIDDER_BALANCE_UPDATE|" + bidder.getUserName(), balance));
            }
        });
    }

    Response processRequest(Request request) {
        if (request == null || request.getAction() == null) return forbidden();
        ActionType action = request.getAction();
        User actor = authenticatedUser;
        if (action != ActionType.LOGIN && action != ActionType.REGISTER && action != ActionType.LOGOUT) {
            if (!hasActiveSession(actor)) {
                return new Response(StatusType.ERROR, "Vui lòng đăng nhập lại.", null);
            }
            if (!canPerform(actor, action)) return forbidden();
        }

        switch (action) {

            // ─── ĐĂNG NHẬP ────────────────────────────────────────────────────
            case LOGIN:
                bindSession(null);
                try {
                    if (!(request.getPayload() instanceof String loginData)) {
                        return new Response(StatusType.ERROR, "Dữ liệu đăng nhập không hợp lệ.", null);
                    }
                    String[] credentials = loginData.split("\\|", 2);
                    if (credentials.length != 2 || credentials[0].isBlank() || credentials[1].isEmpty()) {
                        return new Response(StatusType.ERROR, "Dữ liệu đăng nhập không hợp lệ.", null);
                    }
                    String username = credentials[0];
                    String password = credentials[1];

                    User user = UserManager.getInstance().getUser(username);
                    if (user == null) {
                        return new Response(StatusType.ERROR, "Sai tài khoản hoặc mật khẩu!", null);
                    }
                    synchronized (user) {
                        String oldHash = user.getPassWord();
                        user.login(password);
                        bindSession(user);
                        if (!Objects.equals(oldHash, user.getPassWord())) {
                            ServerApp.getUserDAO().saveDataToFile();
                        }
                    }
                    return new Response(StatusType.SUCCESS, "Đăng nhập thành công!", AccountProfile.of(user));
                } catch (AuthenticationException e) {
                    return new Response(StatusType.ERROR, e.getMessage(), null);
                } catch (Exception e) {
                    return new Response(StatusType.ERROR, "Dữ liệu đăng nhập không hợp lệ.", null);
                }

                // ─── ĐĂNG KÝ ─────────────────────────────────────────────────────
            case REGISTER:
                try {
                    if (!(request.getPayload() instanceof String registerData)) {
                        return new Response(StatusType.ERROR, "Dữ liệu đăng ký không hợp lệ.", null);
                    }
                    String[] data = registerData.split("\\|", -1);
                    if (data.length < 3) {
                        return new Response(StatusType.ERROR, "Dữ liệu đăng ký không đủ.", null);
                    }
                    String regUsername = data[0];
                    String regPassword = data[1];
                    String regEmail    = data[2];
                    String validationError = UserManager.validateRegistration(regUsername, regPassword, regEmail);
                    if (validationError != null) return new Response(StatusType.ERROR, validationError, null);
                    String regRole     = (data.length >= 4) ? data[3] : "Bidder";
                    String adminCode   = (data.length >= 5) ? data[4] : null;

                    boolean success = UserManager.getInstance().register(
                            regUsername, regPassword, regEmail, regRole, adminCode);

                    if (success) {
                        ServerApp.getUserDAO().saveDataToFile();
                        String roleDisplay = switch (regRole.toLowerCase()) {
                            case "seller" -> "Người Bán (Seller)";
                            case "admin"  -> "Quản Trị Viên (Admin)";
                            default       -> "Người Mua (Bidder)";
                        };
                        return new Response(StatusType.SUCCESS,
                                "Đăng ký thành công! Tài khoản " + roleDisplay + " có thể đăng nhập ngay.", null);
                    } else {
                        if ("Admin".equalsIgnoreCase(regRole)) {
                            return new Response(StatusType.ERROR,
                                    "Mã xác nhận Admin không đúng hoặc tên đăng nhập đã tồn tại!", null);
                        }
                        return new Response(StatusType.ERROR,
                                "Tên đăng nhập '" + regUsername + "' đã tồn tại!", null);
                    }
                } catch (Exception e) {
                    return new Response(StatusType.ERROR, "Lỗi khi xử lý đăng ký: " + e.getMessage(), null);
                }

                // ─── ĐẶT GIÁ ─────────────────────────────────────────────────────
            case PLACE_BID:
                try {
                    if (!(request.getPayload() instanceof BidPayload bidData)) {
                        return new Response(StatusType.ERROR, "Dữ liệu đặt giá không hợp lệ.", null);
                    }

                    Auction auction = AuctionManager.getInstance().getAuctionById(bidData.getAuctionId());
                    if (auction == null) {
                        return new Response(StatusType.ERROR, "Phiên đấu giá không tồn tại.", null);
                    }

                    Bidder realBidder = (Bidder) actor;
                    if (!realBidder.getUserName().equals(bidData.getUsername())) {
                        return new Response(StatusType.ERROR, "Tài khoản không hợp lệ.", null);
                    }

                    // ─── Áp dụng Strategy Pattern: Manual Bid ───
                    // Thay thế cách gọi trực tiếp realBidder.placeBid() bằng BidContext
                    // ⇒ Cho phép hoán đổi sang AutoBidStrategy hoặc strategy khác không sửa code này
                    BidTransaction manualTx = new BidTransaction(auction, realBidder, bidData.getBidAmount());
                    BidContext bidContext = new BidContext(ManualBidStrategy.getInstance());
                    Map<Bidder, Double> beforeBalances;
                    synchronized (auction) {
                        if (auction.getStatus() != AuctionStatus.RUNNING && auction.getStatus() != AuctionStatus.OPEN) {
                            return new Response(StatusType.ERROR,
                                    "Phiên đấu giá không ở trạng thái có thể đặt giá. Trạng thái: " + auction.getStatus(), null);
                        }
                        beforeBalances = snapshotParticipantBalances(auction, realBidder);
                        bidContext.executeBid(auction, manualTx);
                    }
                    notifyChangedBalances(beforeBalances, realBidder);

                    AuctionManager.getInstance().updateAuction(auction);

                    // Reschedule auto-close sau khi bid thành công
                    // Lý do: anti-sniping có thể đã thay đổi endTime bên trong processBid()
                    ServerApp.scheduleAutoClose(auction);

                    // Broadcast toàn bộ list để các client tự refresh
                    List<Auction> allAfterBid = AuctionManager.getInstance().getAllAuctions();
                    ServerApp.broadcastAuctionUpdate(allAfterBid, "UPDATE_AUCTION");

                    // Lưu số dư mới của bidder
                    ServerApp.getUserDAO().saveDataToFile();

                    return new Response(StatusType.SUCCESS, "Đặt giá thành công!", realBidder.getBalance());

                } catch (AuctionException e) {
                    return new Response(StatusType.ERROR, e.getMessage(), null);
                } catch (Exception e) {
                    return new Response(StatusType.ERROR, "Lỗi hệ thống khi xử lý đặt giá.", null);
                }

                // ─── TẠO PHIÊN ĐẤU GIÁ ─────────────────────────────────────────
            case CREATE_AUCTION:
                try {
                    if (!(request.getPayload() instanceof Auction submitted)) {
                        return new Response(StatusType.ERROR, "Dữ liệu phiên đấu giá không hợp lệ.", null);
                    }
                    if (submitted.getSeller() == null || !actor.getId().equals(submitted.getSeller().getId())) {
                        return forbidden();
                    }
                    Auction newAuction = AuctionManager.getInstance().createAuction(
                            submitted.getItem(), (Seller) actor, submitted.getStartTime(), submitted.getEndTime());

                    // FIX: Lấy toàn bộ list (đã bao gồm newAuction) để broadcast
                    List<Auction> updatedList = AuctionManager.getInstance().getAllAuctions();

                    // Broadcast với data = List<Auction> — client nhận và renderInventory ngay
                    ServerApp.broadcastAuctionUpdate(updatedList, "AUCTION_CREATED");

                    // FIX: Trả về List (không phải single Auction) để client filter ngay
                    System.out.println("📦 [SERVER] Auction mới tạo: " + newAuction.getItem().getNameItem() +
                            " | Tổng: " + updatedList.size() + " phiên");
                    return auctionList("AUCTION_CREATED", updatedList, actor);

                } catch (IllegalArgumentException | NullPointerException e) {
                    return new Response(StatusType.ERROR, e.getMessage(), null);
                } catch (Exception e) {
                    System.err.println("Lỗi khi tạo phiên đấu giá: " + e.getMessage());
                    return new Response(StatusType.ERROR, "Lỗi hệ thống khi lưu sản phẩm.", null);
                }

                // ─── LẤY DANH SÁCH PHIÊN ─────────────────────────────────────────
            case GET_AUCTION_LIST:
                return auctionList("Danh sách đấu giá", AuctionManager.getInstance().getAllAuctions(), actor);

            // ─── LẤY DANH SÁCH USER ──────────────────────────────────────────
            case GET_USER_LIST:
                return userList("Danh sách User");

            // ─── BAN / UNBAN USER ─────────────────────────────────────────────
            case BAN_USER:
                try {
                    String targetUsername = (String) request.getPayload();
                    User targetUser = UserManager.getInstance().getUser(targetUsername);

                    if (targetUser == null)
                        return new Response(StatusType.ERROR, "Không tìm thấy User.", null);

                    // FIX: Không cho phép ban tài khoản Admin
                    if (targetUser instanceof Admin)
                        return new Response(StatusType.ERROR, "Không thể khóa tài khoản Admin!", null);

                    boolean wasBanned = targetUser.isBanned();
                    targetUser.setBanned(!wasBanned);
                    ServerApp.getUserDAO().saveDataToFile();
                    String act = targetUser.isBanned() ? "khóa" : "mở khóa";

                    // Khi KHÓA → cascade + FORCE_LOGOUT (áp dụng cho cả Bidder lẫn Seller)
                    if (targetUser.isBanned()) {
                        // Cascade cancel: hủy các phiên liên quan đến user bị khóa
                        if (targetUser instanceof Bidder bannedBidder) {
                            // FIX #8: Hủy/reset TẤT CẢ phiên mà bidder đã tham gia (qua bidHistory)
                            List<Auction> bannedBidderAuctions = AuctionManager.getInstance().getAllAuctions();
                            for (Auction a : bannedBidderAuctions) {
                                boolean changed = false;
                                synchronized (a) {
                                    for (var rule : a.getAutoBidRules()) {
                                        if (rule.isActive() && rule.getBidder().getId().equals(bannedBidder.getId())) {
                                            rule.setActive(false);
                                            changed = true;
                                        }
                                    }
                                }
                                boolean eligible = a.getStatus() == AuctionStatus.RUNNING
                                        || a.getStatus() == AuctionStatus.OPEN
                                        || a.getStatus() == AuctionStatus.APPROVED;
                                boolean participated = eligible && a.getBidHistory().stream()
                                        .anyMatch(bt -> bt.getBidder().getUserName()
                                                .equals(bannedBidder.getUserName()));
                                if (participated && a.getHighestBidder() != null
                                        && a.getHighestBidder().getUserName()
                                        .equals(bannedBidder.getUserName())) {
                                    a.refundOnCancel();
                                    a.setStatus(AuctionStatus.CANCELED);
                                    ServerApp.cancelAutoClose(a.getAuctionId());
                                    changed = true;
                                    System.out.println("🚫 [BAN CASCADE] Hủy phiên "
                                            + a.getItem().getNameItem() + " (bidder đang dẫn đầu)");
                                } else if (participated) {
                                    System.out.println("ℹ️ [BAN INFO] Bidder " + bannedBidder.getUserName()
                                            + " tham gia phiên " + a.getItem().getNameItem()
                                            + " nhưng không dẫn đầu — tiếp tục bình thường.");
                                }
                                if (changed) {
                                    AuctionManager.getInstance().updateAuction(a);
                                }
                            }
                            ServerApp.getUserDAO().saveDataToFile();
                            ServerApp.broadcastAuctionUpdate(
                                    AuctionManager.getInstance().getAllAuctions(), "AUCTION_CANCELED");
                        } else if (targetUser instanceof Seller bannedSeller) {
                            Set<Bidder> refundedBidders = new HashSet<>();
                            for (Auction a : AuctionManager.getInstance().getAllAuctions()) {
                                if (!a.getSeller().getUserName().equals(bannedSeller.getUserName())) continue;
                                synchronized (a) {
                                    AuctionStatus status = a.getStatus();
                                    if (status == AuctionStatus.RUNNING || status == AuctionStatus.OPEN) {
                                        Bidder leader = a.getHighestBidder();
                                        a.refundOnCancel();
                                        if (leader != null) refundedBidders.add(leader);
                                    } else if (status != AuctionStatus.PENDING_APPROVAL && status != AuctionStatus.APPROVED) {
                                        continue;
                                    }
                                    a.setStatus(AuctionStatus.CANCELED);
                                }
                                ServerApp.cancelAutoClose(a.getAuctionId());
                                AuctionManager.getInstance().updateAuction(a);
                                System.out.println("🚫 [BAN CASCADE] Hủy phiên "
                                        + a.getItem().getNameItem() + " (seller bị khóa)");
                            }
                            ServerApp.getUserDAO().saveDataToFile();
                            for (Bidder bidder : refundedBidders) {
                                ServerApp.sendToUser(bidder.getId(), new Response(StatusType.SUCCESS,
                                        "BIDDER_REFUND|" + bidder.getUserName(), bidder.getBalance()));
                            }
                            ServerApp.broadcastAuctionUpdate(
                                    AuctionManager.getInstance().getAllAuctions(), "AUCTION_CANCELED");
                        }

                        // FIX: FORCE_LOGOUT áp dụng cho cả Bidder và Seller
                        ServerApp.sendToUser(targetUser.getId(), new Response(
                                StatusType.SUCCESS,
                                "FORCE_LOGOUT|" + targetUsername,
                                null
                        ));
                    }

                    // FIX: Trả về updated user list thay vì null → AdminController refresh ngay
                    return userList("Đã " + act + " tài khoản " + targetUsername + "!");

                } catch (Exception e) {
                    return new Response(StatusType.ERROR, "Lỗi khi xử lý Ban/Unban.", null);
                }

                // ─── HỦY PHIÊN ĐẤU GIÁ ───────────────────────────────────────────
            case CANCEL_AUCTION:
                try {
                    String targetAuctionId = (String) request.getPayload();
                    Auction auctionToCancel = AuctionManager.getInstance().getAuctionById(targetAuctionId);

                    if (auctionToCancel != null) {
                        if (!auctionToCancel.cancelAuction(actor, "")) {
                            return forbidden();
                        }
                        // FIX: Hoàn tiền cho bidder đang thắng (nếu có) trước khi hủy
                        Bidder refundedBidder = auctionToCancel.getHighestBidder();
                        auctionToCancel.refundOnCancel();
                        ServerApp.cancelAutoClose(auctionToCancel.getAuctionId());

                        AuctionManager.getInstance().updateAuction(auctionToCancel);
                        ServerApp.getUserDAO().saveDataToFile();

                        List<Auction> allAfterCancel = AuctionManager.getInstance().getAllAuctions();
                        ServerApp.broadcastAuctionUpdate(allAfterCancel, "AUCTION_CANCELED");

                        // Broadcast số dư mới cho bidder được hoàn tiền
                        if (refundedBidder != null) {
                            String bidderMsg = "BIDDER_REFUND|" + refundedBidder.getUserName();
                            ServerApp.sendToUser(refundedBidder.getId(), new Response(
                                    com.auction.protocol.StatusType.SUCCESS,
                                    bidderMsg,
                                    refundedBidder.getBalance()
                            ));
                            System.out.println("💸 [CANCEL] Đã hoàn tiền cho bidder "
                                    + refundedBidder.getUserName() + ": "
                                    + refundedBidder.getBalance());
                        }

                        return auctionList("Đã hủy phiên và hoàn tiền cho người tham gia!", allAfterCancel, actor);
                    }
                    return new Response(StatusType.ERROR, "Không tìm thấy phiên đấu giá.", null);
                } catch (Exception e) {
                    return new Response(StatusType.ERROR, "Lỗi khi hủy phiên.", null);
                }


                // ─── ADMIN DUYỆT SẢN PHẨM ────────────────────────────────────────
            case APPROVE_AUCTION:
                try {
                    String approveId = (String) request.getPayload();
                    Auction toApprove = AuctionManager.getInstance().getAuctionById(approveId);

                    if (toApprove == null)
                        return new Response(StatusType.ERROR, "Không tìm thấy phiên.", null);
                    if (toApprove.getStatus() != AuctionStatus.PENDING_APPROVAL)
                        return new Response(StatusType.ERROR, "Phiên này không ở trạng thái chờ duyệt.", null);

                    // BUG #4 FIX: Không duyệt phiên đã hết hạn
                    LocalDateTime now = LocalDateTime.now();
                    if (toApprove.getEndTime() != null && toApprove.getEndTime().isBefore(now)) {
                        return new Response(StatusType.ERROR,
                                "❌ Không thể duyệt! Phiên đã hết hạn vào "
                                        + toApprove.getEndTime().format(
                                        java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))
                                        + ".\nVui lòng từ chối phiên này.", null);
                    }

                    // FIX: Auto-LIVE nếu startTime <= now, còn lại set APPROVED (chờ đến giờ)
                    if (toApprove.getStartTime() == null || !toApprove.getStartTime().isAfter(now)) {
                        // Bắt đầu ngay → RUNNING
                        toApprove.setStatus(AuctionStatus.RUNNING);
                        // FIX: Trigger scheduleAutoClose để auction tự kết thúc đúng giờ
                        ServerApp.scheduleAutoClose(toApprove);
                        System.out.println("✅ [ADMIN] Duyệt + RUNNING ngay: " + toApprove.getItem().getNameItem());
                    } else {
                        // Chưa đến giờ → APPROVED, scheduler sẽ chuyển sang RUNNING sau
                        toApprove.setStatus(AuctionStatus.APPROVED);
                        ServerApp.scheduleApprovedToLive(toApprove);
                        System.out.println("✅ [ADMIN] Duyệt → APPROVED (chờ giờ): " + toApprove.getItem().getNameItem());
                    }

                    AuctionManager.getInstance().updateAuction(toApprove);

                    // FIX: Broadcast với toàn bộ List<Auction> — client filter nhất quán
                    List<Auction> allAfterApprove = AuctionManager.getInstance().getAllAuctions();
                    ServerApp.broadcastAuctionUpdate(allAfterApprove, "AUCTION_APPROVED");

                    return auctionList("DUYỆT_OK|" + approveId, allAfterApprove, actor);

                } catch (Exception e) {
                    return new Response(StatusType.ERROR, "Lỗi khi duyệt: " + e.getMessage(), null);
                }

                // ─── ADMIN TỪ CHỐI SẢN PHẨM ──────────────────────────────────────
            case REJECT_AUCTION:
                try {
                    String rejectId = (String) request.getPayload();
                    Auction toReject = AuctionManager.getInstance().getAuctionById(rejectId);

                    if (toReject == null)
                        return new Response(StatusType.ERROR, "Không tìm thấy phiên.", null);

                    synchronized (toReject) {
                        if (toReject.getStatus() != AuctionStatus.PENDING_APPROVAL) {
                            return new Response(StatusType.ERROR, "Chỉ có thể từ chối phiên đang chờ duyệt.", null);
                        }
                        toReject.setStatus(AuctionStatus.REJECTED);
                    }
                    AuctionManager.getInstance().updateAuction(toReject);

                    // FIX: Broadcast với List<Auction>
                    List<Auction> allAfterReject = AuctionManager.getInstance().getAllAuctions();
                    ServerApp.broadcastAuctionUpdate(allAfterReject, "AUCTION_REJECTED");

                    // Fix #12: Gửi thêm thông báo riêng cho Seller để biết phiên bị từ chối
                    String sellerNotify = "AUCTION_REJECTED_SELLER|" + toReject.getSeller().getUserName()
                            + "|" + toReject.getItem().getNameItem();
                    ServerApp.sendToUser(toReject.getSeller().getId(), new Response(StatusType.SUCCESS, sellerNotify, null));

                    System.out.println("❌ [ADMIN] Đã từ chối: " + toReject.getItem().getNameItem());
                    return auctionList("TỪ_CHỐI_OK|" + rejectId, allAfterReject, actor);

                } catch (Exception e) {
                    return new Response(StatusType.ERROR, "Lỗi khi từ chối: " + e.getMessage(), null);
                }
                // ─── CÀI ĐẶT AUTOBID ──────────────────────────────────────────────
                // THÊM ĐOẠN NÀY VÀO TRONG switch(action) của ClientHandler.processRequest(),
                // đặt ngay trước case DEPOSIT (hoặc trước "default").
            case SET_AUTOBID:
                try {
                    if (!(request.getPayload() instanceof AutoBidPayload abPayload)) {
                        return new Response(StatusType.ERROR, "AUTOBID_ERROR: Dữ liệu không hợp lệ.", null);
                    }

                    Auction abAuction = AuctionManager.getInstance()
                            .getAuctionById(abPayload.getAuctionId());
                    if (abAuction == null) {
                        return new Response(StatusType.ERROR, "Phiên đấu giá không tồn tại.", null);
                    }

                    Bidder abBidder = (Bidder) actor;
                    if (!actor.getUserName().equals(abPayload.getBidderId())) return forbidden();

                    if (abPayload.isEnable()) {
                        Map<Bidder, Double> beforeBalances = null;
                        synchronized (abAuction) {
                            if (abAuction.getStatus() != AuctionStatus.RUNNING && abAuction.getStatus() != AuctionStatus.OPEN) {
                                return new Response(StatusType.ERROR,
                                        "AUTOBID_ERROR: Phiên đấu giá không ở trạng thái hoạt động.", null);
                            }
                            abAuction.registerAutoBid(abBidder, abPayload.getMaxAmount(), abPayload.getIncrementAmount());

                            Bidder leader = abAuction.getHighestBidder();
                            if (leader == null || !leader.getUserName().equals(abBidder.getUserName())) {
                                beforeBalances = snapshotParticipantBalances(abAuction, abBidder);
                                abAuction.triggerAutoBidsPublic();
                            }
                        }
                        if (beforeBalances != null) {
                            notifyChangedBalances(beforeBalances, null);
                            ServerApp.scheduleAutoClose(abAuction);
                            // Cập nhật lại bidder balance sau khi autobid
                            ServerApp.getUserDAO().saveDataToFile();
                            // Broadcast update giá mới
                            List<Auction> afterAutoBid = AuctionManager.getInstance().getAllAuctions();
                            ServerApp.broadcastAuctionUpdate(afterAutoBid, "UPDATE_AUCTION");
                            System.out.println("🤖 [AUTOBID IMMEDIATE] Triggered for "
                                    + abBidder.getUserName() + " on " + abAuction.getItem().getNameItem());
                        }

                        // Flush dữ liệu xuống file
                        AuctionManager.getInstance().updateAuction(abAuction);

                        System.out.println("🤖 [AUTOBID BẬT] " + abBidder.getUserName()
                                + " | Phiên: " + abAuction.getItem().getNameItem());

                        return new Response(StatusType.SUCCESS, "AUTOBID_OK",
                                "Đã bật AutoBid thành công!");

                    } else {
                        // TẮT AutoBid: deactivate toàn bộ rule của bidder này trong phiên
                        synchronized (abAuction) {
                            if (abAuction.getAutoBidRules() != null) {
                                abAuction.getAutoBidRules().stream()
                                        .filter(r -> r.getBidder().getUserName()
                                                .equals(abBidder.getUserName()))
                                        .forEach(r -> r.setActive(false));
                            }
                        }

                        AuctionManager.getInstance().updateAuction(abAuction);

                        System.out.println("🤖 [AUTOBID TẮT] " + abBidder.getUserName()
                                + " | Phiên: " + abAuction.getItem().getNameItem());

                        return new Response(StatusType.SUCCESS, "AUTOBID_OK",
                                "Đã tắt AutoBid thành công!");
                    }

                } catch (com.auction.exception.AuctionException e) {
                    return new Response(StatusType.ERROR, "AUTOBID_ERROR: " + e.getMessage(), null);
                } catch (Exception e) {
                    return new Response(StatusType.ERROR, "AUTOBID_ERROR: Lỗi hệ thống khi xử lý AutoBid.", null);
                }

                // ─── NẠP TIỀN ────────────────────────────────────────────────────────
            case DEPOSIT:
                try {
                    if (!(request.getPayload() instanceof String depositData)) {
                        return new Response(StatusType.ERROR, "Dữ liệu không hợp lệ.", null);
                    }
                    String[] parts = depositData.split("\\|", -1);
                    if (parts.length != 2 || parts[1].isBlank()) {
                        return new Response(StatusType.ERROR, "Dữ liệu không hợp lệ.", null);
                    }
                    if (!actor.getUserName().equals(parts[0])) return forbidden();

                    double amount = Double.parseDouble(parts[1].trim());
                    if (!(actor instanceof Bidder) && !(actor instanceof Seller)) {
                        return new Response(StatusType.ERROR, "Không tìm thấy tài khoản.", null);
                    }
                    WalletTransaction wt = (actor instanceof Bidder b)
                            ? b.deposit(amount) : ((Seller) actor).deposit(amount);
                    ServerApp.getUserDAO().saveDataToFile();
                    return new Response(StatusType.SUCCESS, "Nạp tiền thành công!", wt);
                } catch (NumberFormatException e) {
                    return new Response(StatusType.ERROR, "Số tiền không hợp lệ.", null);
                } catch (IllegalArgumentException e) {
                    return new Response(StatusType.ERROR, e.getMessage(), null);
                }

                // ─── RÚT TIỀN ─────────────────────────────────────────────────────
            case WITHDRAW:
                try {
                    if (!(request.getPayload() instanceof String withdrawData)) {
                        return new Response(StatusType.ERROR, "Dữ liệu không hợp lệ.", null);
                    }
                    String[] parts = withdrawData.split("\\|", -1);
                    if (parts.length != 2 || parts[1].isBlank()) {
                        return new Response(StatusType.ERROR, "Dữ liệu không hợp lệ.", null);
                    }
                    if (!actor.getUserName().equals(parts[0])) return forbidden();

                    double amount = Double.parseDouble(parts[1].trim());
                    if (!(actor instanceof Bidder) && !(actor instanceof Seller)) {
                        return new Response(StatusType.ERROR, "Không tìm thấy tài khoản.", null);
                    }
                    WalletTransaction wt = (actor instanceof Bidder b)
                            ? b.withdraw(amount) : ((Seller) actor).withdraw(amount);
                    ServerApp.getUserDAO().saveDataToFile();
                    return new Response(StatusType.SUCCESS, "Rút tiền thành công!", wt);
                } catch (NumberFormatException e) {
                    return new Response(StatusType.ERROR, "Số tiền không hợp lệ.", null);
                } catch (IllegalArgumentException | InsufficientBalanceException e) {
                    return new Response(StatusType.ERROR, e.getMessage(), null);
                }

                // ─── CẬP NHẬT HỒ SƠ ──────────────────────────────────────────────
            case UPDATE_PROFILE:
                try {
                    ProfileUpdatePayload update;
                    if (request.getPayload() instanceof ProfileUpdatePayload payload) {
                        update = payload;
                    } else if (request.getPayload() instanceof String profileData) {
                        String[] parts = profileData.split("\\|", -1);
                        if (parts.length != 3 && parts.length != 4) {
                            return new Response(StatusType.ERROR, "Dữ liệu không hợp lệ.", null);
                        }
                        update = new ProfileUpdatePayload(parts[0], parts[1],
                                parts.length == 4 ? parts[2] : "", parts[parts.length - 1]);
                    } else {
                        return new Response(StatusType.ERROR, "Dữ liệu không hợp lệ.", null);
                    }

                    String username = Objects.toString(update.username(), "");
                    String newEmail = Objects.toString(update.newEmail(), "").trim();
                    String currentPassword = Objects.toString(update.currentPassword(), "");
                    String newPassword = Objects.toString(update.newPassword(), "");
                    if (!actor.getUserName().equals(username)) return forbidden();

                    boolean wantsEmail = !newEmail.isEmpty();
                    boolean wantsPassword = !newPassword.isEmpty();
                    if (!wantsEmail && !wantsPassword) {
                        return new Response(StatusType.ERROR, "Không có thông tin cần cập nhật.", null);
                    }
                    if (wantsEmail && !UserManager.isValidEmail(newEmail)) {
                        return new Response(StatusType.ERROR, "Email không hợp lệ.", null);
                    }
                    synchronized (actor) {
                        if (!hasActiveSession(actor)) {
                            return new Response(StatusType.ERROR, "Vui lòng đăng nhập lại.", null);
                        }
                        if (wantsPassword) {
                            if (currentPassword.isEmpty()) {
                                return new Response(StatusType.ERROR, "Vui lòng nhập mật khẩu hiện tại để đổi mật khẩu.", null);
                            }
                            if (!actor.verifyPassword(currentPassword)) {
                                return new Response(StatusType.ERROR, "Mật khẩu hiện tại không đúng.", null);
                            }
                            if (newPassword.length() < 6) {
                                return new Response(StatusType.ERROR, "Mật khẩu mới phải có ít nhất 6 ký tự.", null);
                            }
                        }
                        if (wantsEmail) actor.setEmail(newEmail);
                        if (wantsPassword) {
                            actor.changePassword(newPassword);
                            bindSession(actor);
                        }
                    }
                    ServerApp.getUserDAO().saveDataToFile();
                    String successMsg = wantsEmail
                            ? "Thay đổi email thành công!"
                            : "Đổi mật khẩu thành công!";
                    return new Response(StatusType.SUCCESS, successMsg, AccountProfile.of(actor));
                } catch (Exception e) {
                    return new Response(StatusType.ERROR, "Lỗi khi cập nhật: " + e.getMessage(), null);
                }

                // ─── ĐĂNG XUẤT ────────────────────────────────────────────────────
            case LOGOUT:
                bindSession(null);
                return new Response(StatusType.SUCCESS, Response.LOGGED_OUT, null);

            default:
                return new Response(StatusType.ERROR, "Server không hỗ trợ hành động này.", null);
        }
    }

    private void closeConnections() {
        try {
            ServerApp.removeClient(this);
            if (in != null) in.close();
            if (out != null) out.close();
            if (socket != null) socket.close();
        } catch (IOException e) {
            System.err.println("Lỗi khi đóng kết nối luồng Client.");
        }
    }
}
