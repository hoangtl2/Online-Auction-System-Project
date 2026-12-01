package com.auction.server;

import com.auction.model.*;
import com.auction.protocol.*;
import com.auction.utils.UserManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AuctionPrivacyTest {
    private final Seller seller = new Seller("privacy-seller", "secret", "seller@example.test");
    private final Bidder bidder = new Bidder("privacy-bidder", "secret", "bidder@example.test", 900);
    private final Admin admin = new Admin("privacy-admin", "secret", "admin@example.test", "old-admin-secret");
    private final Auction auction = new Auction(new Art("Print", "Signed", 20, "Artist", 2020), seller,
            LocalDateTime.now().minusHours(1), LocalDateTime.now().plusHours(1));

    private static class Connection extends ClientHandler {
        final List<Response> messages = new ArrayList<>();
        Connection() { super(null); }
        @Override public void sendResponse(Response response) { messages.add(response); }
    }

    private Connection login(User user) {
        UserManager.getInstance().addUser(user);
        Connection connection = new Connection();
        Response response = connection.processRequest(new Request(ActionType.LOGIN, user.getUserName() + "|secret"));
        assertEquals(StatusType.SUCCESS, response.getStatus());
        assertInstanceOf(AccountProfile.class, response.getData());
        return connection;
    }

    @AfterEach
    void removeAccounts() {
        for (User user : List.of(seller, bidder, admin)) UserManager.getInstance().removeUser(user.getUserName());
    }

    private Object roundTrip(Object payload) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ObjectOutputStream(bytes)) { out.writeObject(payload); }
        try (var in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            in.setObjectInputFilter(info -> {
                Class<?> type = info.serialClass();
                if (type != null && (User.class.isAssignableFrom(type) || type == Auction.class
                        || type == AutoBidRule.class || type == BidTransaction.class)) {
                    return ObjectInputFilter.Status.REJECTED;
                }
                return ObjectInputFilter.Status.UNDECIDED;
            });
            return in.readObject();
        }
    }

    @Test
    void publicAuctionAndPersonalHistoryHaveNoBackReferencesToStoredModels() throws Exception {
        auction.setStatus(AuctionStatus.RUNNING);
        BidTransaction tx = new BidTransaction(auction, bidder, 35);
        auction.processBid(tx);
        auction.registerAutoBid(bidder, 700, 5);
        AuctionView view = (AuctionView) roundTrip(AuctionView.of(auction));
        Auction display = Auction.fromView(view);
        assertEquals(35, display.getCurrentHighestBid());
        assertEquals(tx.getTimestamp(), display.getBidHistory().get(0).getTimestamp());
        assertEquals(bidder.getId(), display.getHighestBidder().getId());
        assertNull(display.getSeller().getEmail());
        assertNull(display.getHighestBidder().getPassWord());
        assertEquals(0, display.getHighestBidder().getBalance());
        assertTrue(display.getAutoBidRules().isEmpty());
        assertEquals(1, auction.getAutoBidRules().size());

        bidder.addWalletTransaction(new WalletTransaction(WalletTransaction.Type.DEPOSIT, 10, bidder.getBalance()));
        AccountProfile profile = (AccountProfile) roundTrip(AccountProfile.of(bidder));
        Bidder owner = (Bidder) profile.toUser();
        assertEquals(bidder.getBalance(), owner.getBalance());
        assertEquals(bidder.getEmail(), owner.getEmail());
        assertNull(owner.getPassWord());
        assertEquals(1, owner.getWalletHistory().size());
        assertEquals(auction.getId(), owner.getTransactionHistory().get(0).getAuction().getId());
    }

    @Test
    void adminDirectoryContainsOnlyAccountSummaries() throws Exception {
        login(bidder);
        Connection connection = login(admin);
        Response response = connection.processRequest(new Request(ActionType.GET_USER_LIST, null));
        List<?> rows = (List<?>) roundTrip(response.getData());
        AccountSummary row = rows.stream().map(AccountSummary.class::cast)
                .filter(u -> u.id().equals(bidder.getId())).findFirst().orElseThrow();
        assertEquals(bidder.getEmail(), row.email());
        assertEquals(AccountSummary.Role.BIDDER, row.role());
        assertFalse(row.banned());
        assertEquals(0, ((Bidder) row.toUser()).getBalance());
    }

    @Test
    void updatesRespectVisibilityAndPrivateEventsReachOnlyTheNamedAccount() {
        Connection owner = login(seller);
        Connection other = login(bidder);
        Connection moderator = login(admin);
        List<AuctionView> views = List.of(AuctionView.of(auction));
        for (Connection client : List.of(owner, other, moderator)) client.sendAuctionUpdate(views, "AUCTION_CREATED");
        assertEquals(views, owner.messages.get(0).getData());
        assertEquals(views, moderator.messages.get(0).getData());
        assertEquals(List.of(), other.messages.get(0).getData());

        Response balance = new Response(StatusType.SUCCESS, "SELLER_BALANCE_UPDATE|" + seller.getUserName(), 30.0);
        for (Connection client : List.of(owner, other, moderator)) client.sendToUser(seller.getId(), balance);
        assertEquals(2, owner.messages.size());
        assertEquals(1, other.messages.size());
        assertEquals(1, moderator.messages.size());
        seller.setBanned(true);
        owner.sendToUser(seller.getId(), balance);
        assertEquals(2, owner.messages.size());
        Response logout = new Response(StatusType.SUCCESS, "FORCE_LOGOUT|" + seller.getUserName(), null);
        owner.sendToUser(seller.getId(), logout);
        assertSame(logout, owner.messages.get(2));
    }
}
