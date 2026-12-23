package com.auction.server;

import com.auction.dao.impl.AuctionDAOImpl;
import com.auction.dao.impl.UserDAOImpl;
import com.auction.model.Auction;
import com.auction.model.AuctionStatus;
import com.auction.model.Bidder;
import com.auction.model.BidTransaction;
import com.auction.model.Seller;
import com.auction.model.User;
import com.auction.protocol.AuctionView;
import com.auction.protocol.Response;
import com.auction.protocol.StatusType;
import com.auction.utils.AuctionManager;
import com.auction.utils.UserManager;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;

/**
 * ServerApp — Main server với auto-live scheduler và auto-close trigger.
 *
 * FIXES THỰC HIỆN:
 * 1. scheduleAutoClose(auction): gọi ngay sau khi approve nếu auction RUNNING
 *    → auction tự kết thúc đúng giờ và broadcast AUCTION_ENDED
 * 2. scheduleApprovedToLive(auction): dùng cho auction APPROVED có startTime tương lai
 *    → chờ đến startTime → set RUNNING → broadcast AUCTION_WENT_LIVE
 * 3. autoLiveChecker: ScheduledExecutorService chạy mỗi 30s
 *    → kiểm tra APPROVED auctions có đến giờ chưa → set RUNNING
 * 4. Settlement: tự động settle khi auction kết thúc (chuyển tiền seller)
 */
public class ServerApp {

    private static final int PORT = 8888;

    private static final List<ClientHandler> clients = new CopyOnWriteArrayList<>();
    private static final Map<String, List<ClientHandler>> auctionViewers = new ConcurrentHashMap<>();

    private static final AuctionDAOImpl auctionDAO = new AuctionDAOImpl();
    private static volatile UserDAOImpl userDAO = new UserDAOImpl();

    private static final ExecutorService threadPool = Executors.newCachedThreadPool();

    // FIX BUG #2: Scheduler cho auto-live và auto-close
    private static final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(4);

    // FIX BUG #2: Map lưu ScheduledFuture cho từng auction để cancel + reschedule khi endTime đổi
    private static final ConcurrentHashMap<String, ScheduledFuture<?>> autoCloseTasks = new ConcurrentHashMap<>();

    static void rebindLoadedReferences() {
        for (Auction auction : AuctionManager.getInstance().getAllAuctions()) {
            auction.rebindUsers(username -> UserManager.getInstance().getUser(username));
        }
        for (User user : UserManager.getInstance().getAllUsers()) {
            if (user instanceof Bidder bidder) {
                bidder.rebindAuctions(id -> AuctionManager.getInstance().getAuctionById(id));
            }
        }
    }

    public static void main(String[] args) {
        System.out.println("🚀 Đang khởi động Server Đấu Giá...");

        AuctionManager.getInstance().setAuctionDAO(auctionDAO);

        // 1. Tải dữ liệu từ file vào RAM
        userDAO.loadDataFromFile();
        auctionDAO.loadDataFromFile();
        rebindLoadedReferences();
        System.out.println("📦 Dữ liệu đã được nạp lên bộ nhớ hoàn tất.");

        // FIX: Sau khi load, schedule auto-close cho các RUNNING auctions còn lại
        for (Auction a : AuctionManager.getInstance().getAllAuctions()) {
            if (a.getStatus() == AuctionStatus.RUNNING || a.getStatus() == AuctionStatus.OPEN) {
                scheduleAutoClose(a);
            } else if (a.getStatus() == AuctionStatus.APPROVED) {
                scheduleApprovedToLive(a);
            } else if (a.getStatus() == AuctionStatus.FINISHED && a.getHighestBidder() != null) {
                finishAuction(a);
            }
        }

        // 2. Seed dữ liệu mẫu nếu chưa có
        if (AuctionManager.getInstance().getAllAuctions().isEmpty()) {
            System.out.println("⚠️ Không có dữ liệu cũ, đang tạo sản phẩm mẫu để demo...");
            try {
                User existing = UserManager.getInstance().getUser("seller");
                Seller demoSeller;
                if (existing instanceof Seller s) {
                    demoSeller = s;
                } else if (existing == null) {
                    demoSeller = new Seller("seller", "123456", "seller@gmail.com");
                    UserManager.getInstance().addUser(demoSeller);
                    userDAO.saveDataToFile();
                } else {
                    System.err.println("⚠️ Bỏ qua tạo sản phẩm mẫu vì tài khoản 'seller' không phải là Seller.");
                    demoSeller = null;
                }

                if (demoSeller != null) {
                    com.auction.model.Art art = new com.auction.model.Art(
                        "Tranh Đêm Đầy Sao (Phiên bản kỹ thuật số)", "Tác phẩm nổi tiếng của Van Gogh.",
                        15_000_000.0, "Vincent van Gogh", 1889);
                    Auction auction1 = AuctionManager.getInstance().createAuction(
                        art, demoSeller, LocalDateTime.now(), LocalDateTime.now().plusDays(2));
                    auction1.setStatus(AuctionStatus.RUNNING);
                    AuctionManager.getInstance().updateAuction(auction1);
                    scheduleAutoClose(auction1);

                    com.auction.model.Electronics elec = new com.auction.model.Electronics(
                        "MacBook Pro M3 Max 16-inch", "Chip M3 Max, 48GB RAM, 1TB SSD, màu Space Black.",
                        35_000_000.0, "Apple", 12);
                    Auction auction2 = AuctionManager.getInstance().createAuction(
                        elec, demoSeller, LocalDateTime.now(), LocalDateTime.now().plusDays(1));
                    auction2.setStatus(AuctionStatus.RUNNING);
                    AuctionManager.getInstance().updateAuction(auction2);
                    scheduleAutoClose(auction2);

                    com.auction.model.Vehicle car = new com.auction.model.Vehicle(
                        "Ferrari 488 GTB 2022", "Siêu xe Ferrari 488 GTB, màu đỏ Rosso Corsa.",
                        850_000_000.0, "V8 Turbo", 12500.0);
                    AuctionManager.getInstance().createAuction(
                        car, demoSeller, LocalDateTime.now(), LocalDateTime.now().plusDays(5));

                    System.out.println("✅ Đã tạo 3 sản phẩm mẫu (2 RUNNING + 1 PENDING_APPROVAL)");
                }
            } catch (Exception e) {
                System.err.println("❌ Lỗi tạo hàng mẫu: " + e.getMessage());
            }
        }

        // 3. FIX: Auto-live checker — chạy mỗi 30 giây để chuyển APPROVED → RUNNING khi đến giờ
        scheduler.scheduleAtFixedRate(() -> {
            try {
                boolean anyChange = false;
                for (Auction a : AuctionManager.getInstance().getAllAuctions()) {
                    if (a.getStatus() == AuctionStatus.APPROVED) {
                        LocalDateTime now = LocalDateTime.now();
                        if (a.getStartTime() != null && !a.getStartTime().isAfter(now)) {
                            a.setStatus(AuctionStatus.RUNNING);
                            AuctionManager.getInstance().updateAuction(a);
                            scheduleAutoClose(a);
                            anyChange = true;
                            System.out.println("🔴 [AUTO-LIVE] Phiên bắt đầu: " + a.getItem().getNameItem());
                        }
                    }
                }
                if (anyChange) {
                    auctionDAO.saveDataToFile();
                    broadcastAuctionUpdate(AuctionManager.getInstance().getAllAuctions(), "AUCTION_WENT_LIVE");
                }
            } catch (Exception e) {
                System.err.println("⚠️ Lỗi auto-live checker: " + e.getMessage());
            }
        }, 10, 30, TimeUnit.SECONDS);

        // 4. Shutdown hook
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("\n⚠️ Server đang tắt. Tiến hành lưu toàn bộ dữ liệu...");
            userDAO.saveDataToFile();
            auctionDAO.saveDataToFile();
            scheduler.shutdown();
            threadPool.shutdown();
            try {
                if (!threadPool.awaitTermination(5, TimeUnit.SECONDS)) threadPool.shutdownNow();
            } catch (InterruptedException e) {
                threadPool.shutdownNow();
            }
            System.out.println("💾 Đã lưu dữ liệu an toàn xuống file.");
        }));

        // 5. Bắt đầu lắng nghe kết nối
        try (ServerSocket serverSocket = new ServerSocket(PORT)) {
            System.out.println("✅ Server đang lắng nghe tại cổng " + PORT);

            while (true) {
                Socket clientSocket = serverSocket.accept();
                System.out.println("👋 Có khách mới kết nối: " + clientSocket.getInetAddress());

                ClientHandler handler = new ClientHandler(clientSocket);
                addClient(handler);
                threadPool.execute(handler);
            }

        } catch (IOException e) {
            System.err.println("❌ Lỗi mạng Server: " + e.getMessage());
        }
    }

    /**
     * FIX BUG #2: Lên lịch tự động kết thúc phiên.
     * Nếu đã có task cũ cho auction này → cancel trước rồi mới schedule mới.
     * Đảm bảo khi anti-sniping/autobid kéo dài endTime, task cũ bị hủy,
     * task mới sẽ fire đúng theo endTime mới.
     */
    public static synchronized void scheduleAutoClose(Auction auction) {
        if (auction == null || auction.getEndTime() == null) return;

        long millisUntilEnd = java.time.Duration.between(LocalDateTime.now(), auction.getEndTime()).toMillis();
        // Tránh gọi đệ quy finishAuction khi còn dưới 1 ms.
        if (millisUntilEnd == 0 && LocalDateTime.now().isBefore(auction.getEndTime())) {
            millisUntilEnd = 1;
        }

        cancelAutoClose(auction.getAuctionId());
        if (millisUntilEnd <= 0) {
            finishAuction(auction);
            return;
        }

        ScheduledFuture<?> newTask = scheduler.schedule(() -> {
            try {
                finishAuction(auction);
            } catch (Exception e) {
                System.err.println("❌ Lỗi auto-close: " + e.getMessage());
            }
        }, millisUntilEnd, TimeUnit.MILLISECONDS);

        // Lưu task mới vào map
        autoCloseTasks.put(auction.getAuctionId(), newTask);

        System.out.println("⏰ [AUTO-CLOSE] Phiên \"" + auction.getItem().getNameItem() +
            "\" sẽ kết thúc sau " + millisUntilEnd + " ms.");
    }

    /**
     * FIX: Lên lịch chuyển APPROVED → RUNNING khi đến startTime.
     * Dành cho auction đã duyệt nhưng chưa đến giờ bắt đầu.
     */
    public static void scheduleApprovedToLive(Auction auction) {
        if (auction.getStartTime() == null) return;

        long secondsUntilStart = java.time.temporal.ChronoUnit.SECONDS.between(
                LocalDateTime.now(), auction.getStartTime());

        if (secondsUntilStart <= 0) {
            // Đã đến giờ rồi — chuyển RUNNING ngay
            auction.setStatus(AuctionStatus.RUNNING);
            AuctionManager.getInstance().updateAuction(auction);
            scheduleAutoClose(auction);
            return;
        }

        scheduler.schedule(() -> {
            try {
                if (auction.getStatus() == AuctionStatus.APPROVED) {
                    auction.setStatus(AuctionStatus.RUNNING);
                    AuctionManager.getInstance().updateAuction(auction);
                    auctionDAO.saveDataToFile();
                    scheduleAutoClose(auction);
                    broadcastAuctionUpdate(AuctionManager.getInstance().getAllAuctions(), "AUCTION_WENT_LIVE");
                    System.out.println("🔴 [AUTO-LIVE] \"" + auction.getItem().getNameItem() + "\" bắt đầu!");
                }
            } catch (Exception e) {
                System.err.println("❌ Lỗi scheduleApprovedToLive: " + e.getMessage());
            }
        }, secondsUntilStart, TimeUnit.SECONDS);

        System.out.println("📅 [SCHEDULE] Phiên \"" + auction.getItem().getNameItem() +
            "\" sẽ bắt đầu sau " + secondsUntilStart + " giây.");
    }

    static synchronized void cancelAutoClose(String auctionId) {
        if (auctionId == null) return;
        ScheduledFuture<?> task = autoCloseTasks.remove(auctionId);
        if (task != null) task.cancel(false);
    }

    static synchronized void finishAuction(Auction auction) {
        if (auction == null) return;

        synchronized (auction) {
            AuctionStatus status = auction.getStatus();
            if (status == AuctionStatus.PAID || status == AuctionStatus.CANCELED
                    || status == AuctionStatus.REJECTED || status == AuctionStatus.PENDING_APPROVAL) {
                autoCloseTasks.remove(auction.getAuctionId());
                return;
            }
            if (status == AuctionStatus.FINISHED && auction.getHighestBidder() == null) {
                autoCloseTasks.remove(auction.getAuctionId());
                return;
            }

            if (status != AuctionStatus.FINISHED) {
                if (auction.getEndTime() != null && LocalDateTime.now().isBefore(auction.getEndTime())) {
                    scheduleAutoClose(auction);
                    return;
                }
                auction.setStatus(AuctionStatus.FINISHED);
            }

            // Sau khi đọc file, seller trong auction có thể là bản sao của seller trong UserManager.
            Seller auctionSeller = auction.getSeller();
            if (auctionSeller != null) {
                User managedSellerUser = UserManager.getInstance().getUser(auctionSeller.getUserName());
                if (managedSellerUser instanceof Seller managedSeller && managedSeller != auctionSeller) {
                    auction.setSeller(managedSeller);
                }
            }
            auction.settleAuction();
        }

        autoCloseTasks.remove(auction.getAuctionId());
        AuctionManager.getInstance().updateAuction(auction);
        userDAO.saveDataToFile();

        // Broadcast với toàn bộ list
        broadcastAuctionUpdate(AuctionManager.getInstance().getAllAuctions(), "AUCTION_ENDED");

        if (auction.getHighestBidder() != null && auction.getSeller() != null) {
            Seller seller = auction.getSeller();

            // Broadcast balance mới cho Seller
            String sellerMsg = "SELLER_BALANCE_UPDATE|" + seller.getUserName();
            sendToUser(seller.getId(), new Response(
                StatusType.SUCCESS,
                sellerMsg,
                seller.getBalance()
            ));
            System.out.println("💰 [SETTLEMENT BROADCAST] Seller " + seller.getUserName()
                + " số dư mới: " + seller.getBalance());

            // Broadcast AuctionEarning để client sync lịch sử nhận tiền ngay lập tức
            if (!seller.getEarningHistory().isEmpty()) {
                com.auction.model.AuctionEarning latestEarning = seller.getEarningHistory().get(0);
                String earningMsg = "SELLER_EARNING_UPDATE|" + seller.getUserName();
                sendToUser(seller.getId(), new Response(
                    StatusType.SUCCESS,
                    earningMsg,
                    latestEarning
                ));
                System.out.println("📋 [EARNING BROADCAST] Seller " + seller.getUserName()
                    + " nhận earning: " + latestEarning.getItemName());
            }

            // FIX BUG D: Broadcast balance update cho TẤT CẢ bidders đã tham gia (trừ winner).
            // Trong quá trình đấu giá, mỗi khi bị vượt giá, highestBidder cũ đã được hoàn tiền
            // trong RAM server (qua processBid/triggerAutoBids), nhưng client chưa nhận được
            // balance update sau khi phiên kết thúc hoàn toàn.
            String winnerName = auction.getHighestBidder().getUserName();
            Set<String> notifiedBidders = new HashSet<>();
            notifiedBidders.add(winnerName); // Winner đã nhận balance qua PLACE_BID response

            for (BidTransaction bt : auction.getBidHistory()) {
                String bidderName = bt.getBidder().getUserName();
                if (notifiedBidders.contains(bidderName)) continue;
                notifiedBidders.add(bidderName);

                // Lấy bidder từ UserManager (đảm bảo lấy object đúng)
                User managedUser = UserManager.getInstance().getUser(bidderName);
                if (managedUser instanceof Bidder loser) {
                    String loserMsg = "BIDDER_BALANCE_UPDATE|" + bidderName;
                    sendToUser(loser.getId(), new Response(
                        StatusType.SUCCESS,
                        loserMsg,
                        loser.getBalance()
                    ));
                    System.out.println("💸 [LOSER BALANCE BROADCAST] Bidder " + bidderName
                        + " số dư sau phiên: " + loser.getBalance());
                }
            }

        } else if (auction.getHighestBidder() == null && auction.getSeller() != null) {
            // Phiên kết thúc không có người mua — thông báo cho Seller
            String nobuyer = "AUCTION_NO_BUYER|" + auction.getSeller().getUserName()
                + "|" + auction.getItem().getNameItem();
            sendToUser(auction.getSeller().getId(), new Response(
                StatusType.SUCCESS,
                nobuyer,
                null
            ));
            System.out.println("📭 [NO BUYER] Phiên \"" + auction.getItem().getNameItem()
                + "\" kết thúc không có người mua. Đã thông báo Seller.");
        }
    }

    // ─── BROADCAST HELPERS ────────────────────────────────────────────────────

    static void sendToUser(String recipientId, Response response) {
        for (ClientHandler client : clients) {
            client.sendToUser(recipientId, response);
        }
    }

    public static void broadcastAuctionUpdate(List<Auction> auctions, String message) {
        List<AuctionView> views = auctions.stream().map(AuctionView::of).toList();
        for (ClientHandler client : clients) {
            client.sendAuctionUpdate(views, message);
        }
    }

    public static void joinAuctionView(String auctionId, ClientHandler client) {
        auctionViewers.putIfAbsent(auctionId, new CopyOnWriteArrayList<>());
        auctionViewers.get(auctionId).add(client);
    }

    public static void leaveAuctionView(String auctionId, ClientHandler client) {
        if (auctionViewers.containsKey(auctionId)) {
            auctionViewers.get(auctionId).remove(client);
        }
    }

    static void setUserDAO(UserDAOImpl dao) {
        userDAO = dao == null ? new UserDAOImpl() : dao;
    }

    static void addClient(ClientHandler clientHandler) {
        if (clientHandler != null) clients.add(clientHandler);
    }

    public static void removeClient(ClientHandler clientHandler) {
        clients.remove(clientHandler);
        for (List<ClientHandler> viewers : auctionViewers.values()) {
            viewers.remove(clientHandler);
        }
        System.out.println("📉 Đã ngắt kết nối một client. Tổng số client: " + clients.size());
    }

    public static AuctionDAOImpl getAuctionDAO() { return auctionDAO; }
    public static UserDAOImpl getUserDAO()       { return userDAO; }
}
