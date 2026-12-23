package com.auction.server;

import com.auction.dao.IAuctionDAO;
import com.auction.dao.impl.UserDAOImpl;
import com.auction.model.*;
import com.auction.protocol.*;
import com.auction.utils.AuctionManager;
import com.auction.utils.UserManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;

import static com.auction.model.AuctionStatus.*;
import static com.auction.protocol.ActionType.*;
import static com.auction.protocol.StatusType.ERROR;
import static com.auction.protocol.StatusType.SUCCESS;
import static org.junit.jupiter.api.Assertions.*;

class ClientHandlerAuctionLifecycleTest {
    private final Seller seller = new Seller("life-seller", "secret", "seller@example.test");
    private final Admin admin = new Admin("life-admin", "secret", "admin@example.test", "ADMIN");
    private final Bidder first = new Bidder("life-first", "secret", "first@example.test", 500);
    private final Bidder second = new Bidder("life-second", "secret", "second@example.test", 500);
    private final MemoryAuctionDAO dao = new MemoryAuctionDAO();
    private final Map<User, Connection> connections = new HashMap<>();

    private static class MemoryAuctionDAO implements IAuctionDAO {
        private final Map<String, Auction> auctions = new HashMap<>();

        @Override public boolean save(Auction value) { return auctions.putIfAbsent(value.getAuctionId(), value) == null; }
        @Override public boolean update(Auction value) { return auctions.replace(value.getAuctionId(), value) != null; }
        @Override public boolean delete(String id) { return auctions.remove(id) != null; }
        @Override public Auction findById(String id) { return auctions.get(id); }
        @Override public List<Auction> findAll() { return new ArrayList<>(auctions.values()); }
    }

    private static class Connection extends ClientHandler {
        private final List<Response> responses = new ArrayList<>();

        Connection() { super(null); }

        @Override public void sendResponse(Response response) { responses.add(response); }
    }

    @BeforeEach
    void setUp() {
        AuctionManager.getInstance().setAuctionDAO(dao);
        ServerApp.setUserDAO(new UserDAOImpl() {
            @Override public boolean saveDataToFile() { return true; }
        });
        for (User user : List.of(seller, admin, first, second)) {
            assertNull(UserManager.getInstance().getUser(user.getUserName()));
            UserManager.getInstance().addUser(user);
            Connection connection = new Connection();
            connections.put(user, connection);
            assertEquals(SUCCESS, request(user, LOGIN, user.getUserName() + "|secret"));
            ServerApp.addClient(connection);
        }
    }

    @AfterEach
    void tearDown() {
        for (Auction auction : dao.findAll()) {
            ServerApp.cancelAutoClose(auction.getAuctionId());
        }
        connections.values().forEach(ServerApp::removeClient);
        AuctionManager.getInstance().setAuctionDAO(null);
        ServerApp.setUserDAO(null);
        connections.keySet().forEach(user -> UserManager.getInstance().removeUser(user.getUserName()));
    }

    private StatusType request(User actor, ActionType action, Object payload) {
        return connections.get(actor).processRequest(new Request(action, payload)).getStatus();
    }

    private Auction auction(AuctionStatus status, LocalDateTime start) {
        Auction auction = new Auction(new Art("Print", "Signed", 100, "Artist", 2020),
                seller, start, LocalDateTime.now().plusHours(2));
        auction.setStatus(status);
        assertTrue(dao.save(auction));
        return auction;
    }

    private Auction auction(AuctionStatus status) {
        return auction(status, LocalDateTime.now().minusHours(1));
    }

    private StatusType bid(Auction auction, Bidder bidder, double amount) {
        return request(bidder, PLACE_BID, new BidPayload(auction.getAuctionId(), bidder.getUserName(), amount));
    }

    private StatusType enableAutoBid(Auction auction, Bidder bidder) {
        return request(bidder, SET_AUTOBID,
                new AutoBidPayload(auction.getAuctionId(), bidder.getUserName(), 300, 10, true));
    }

    private void assertBiddingBlocked(Auction auction) {
        AuctionStatus original = auction.getStatus();
        assertEquals(ERROR, bid(auction, first, 150));
        assertEquals(ERROR, enableAutoBid(auction, first));
        assertEquals(original, auction.getStatus());
        assertTrue(auction.getAutoBidRules().isEmpty());
        assertTrue(auction.getBidHistory().isEmpty());
        assertTrue(first.getTransactionHistory().isEmpty());
        assertEquals(500, first.getBalance());
    }

    @Test
    void pendingAuctionBlocksBidding() {
        assertBiddingBlocked(auction(PENDING_APPROVAL));
    }

    @Test
    void approvedAuctionBlocksBidding() {
        assertBiddingBlocked(auction(APPROVED));
    }

    @Test
    void rejectedAuctionBlocksBidding() {
        assertBiddingBlocked(auction(REJECTED));
    }

    @Test
    void runningAuctionBlocksBiddingBeforeStart() {
        assertBiddingBlocked(auction(RUNNING, LocalDateTime.now().plusHours(1)));
    }

    private void assertSingleBid(Bidder bidder, Auction auction, double amount) {
        assertEquals(1, bidder.getTransactionHistory().size());
        BidTransaction transaction = bidder.getTransactionHistory().get(0);
        assertSame(auction, transaction.getAuction());
        assertSame(bidder, transaction.getBidder());
        assertEquals(amount, transaction.getBidAmount());
    }

    private void assertBalanceMessage(Bidder bidder, String event, double expected) {
        assertEquals(expected, bidder.getBalance());
        String message = event + "|" + bidder.getUserName();
        List<Response> matches = connections.get(bidder).responses.stream()
                .filter(response -> message.equals(response.getMessage())).toList();
        assertEquals(1, matches.size(), message);
        assertEquals(SUCCESS, matches.get(0).getStatus());
        assertEquals(expected, assertInstanceOf(Double.class, matches.get(0).getData()).doubleValue());
    }

    private Auction withLeader() throws Exception {
        Auction auction = auction(RUNNING);
        auction.processBid(new BidTransaction(auction, first, 150));
        assertSame(first, auction.getHighestBidder());
        assertEquals(350, first.getBalance());
        return auction;
    }

    @Test
    void manualBidRecordsOneTransactionAndNotifiesOutbidLeader() throws Exception {
        Auction auction = withLeader();
        assertEquals(SUCCESS, bid(auction, second, 200));

        assertSame(second, auction.getHighestBidder());
        assertSingleBid(second, auction, 200);
        assertEquals(300, second.getBalance());
        assertBalanceMessage(first, "BIDDER_BALANCE_UPDATE", 500);
    }

    @Test
    void manualBidNotifiesAutoBidderAfterImmediateCounterBid() throws Exception {
        Auction auction = withLeader();
        assertEquals(SUCCESS, enableAutoBid(auction, first));
        assertEquals(SUCCESS, bid(auction, second, 200));

        assertSingleBid(second, auction, 200);
        assertEquals(500, second.getBalance());
        assertSame(first, auction.getHighestBidder());
        assertEquals(210, auction.getCurrentHighestBid());
        assertBalanceMessage(first, "BIDDER_BALANCE_UPDATE", 290);
    }

    @Test
    void enablingAutoBidImmediatelyNotifiesBothAffectedBidders() throws Exception {
        Auction auction = withLeader();
        assertEquals(SUCCESS, enableAutoBid(auction, second));

        assertSame(second, auction.getHighestBidder());
        assertEquals(160, auction.getCurrentHighestBid());
        assertBalanceMessage(second, "BIDDER_BALANCE_UPDATE", 340);
        assertBalanceMessage(first, "BIDDER_BALANCE_UPDATE", 500);
    }

    @Test
    void directBidChargesAndRecordsExactlyOnce() throws Exception {
        Auction auction = auction(RUNNING);
        first.placeBid(auction, 150);

        assertEquals(350, first.getBalance());
        assertSingleBid(first, auction, 150);
    }

    @Test
    void adminCannotRejectRunningFinishedOrPaidAuctions() {
        for (AuctionStatus status : List.of(RUNNING, FINISHED, PAID)) {
            Auction auction = auction(status);
            assertEquals(ERROR, request(admin, REJECT_AUCTION, auction.getAuctionId()), status.name());
            assertEquals(status, auction.getStatus());
        }
    }

    @Test
    void adminCanRejectPendingAuction() {
        Auction auction = auction(PENDING_APPROVAL);
        assertEquals(SUCCESS, request(admin, REJECT_AUCTION, auction.getAuctionId()));
        assertEquals(REJECTED, auction.getStatus());
    }

    private Map<?, ?> autoCloseTasks() throws ReflectiveOperationException {
        var field = ServerApp.class.getDeclaredField("autoCloseTasks");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(null);
    }

    private ScheduledFuture<?> scheduleClose(Auction auction) throws ReflectiveOperationException {
        ServerApp.scheduleAutoClose(auction);
        ScheduledFuture<?> task = assertInstanceOf(ScheduledFuture.class,
                autoCloseTasks().get(auction.getAuctionId()));
        assertFalse(task.isDone());
        return task;
    }

    private void assertCanceledAndRefunded(Auction auction, ScheduledFuture<?> task)
            throws ReflectiveOperationException {
        assertEquals(CANCELED, auction.getStatus());
        assertBalanceMessage(first, "BIDDER_REFUND", 500);
        assertFalse(autoCloseTasks().containsKey(auction.getAuctionId()));
        assertTrue(task.isCancelled());
    }

    @Test
    void banningSellerCancelsActiveInventoryAndRefundsLeader() throws Exception {
        Auction running = withLeader();
        Auction pending = auction(PENDING_APPROVAL);
        Auction approved = auction(APPROVED);
        ScheduledFuture<?> task = scheduleClose(running);

        assertEquals(SUCCESS, request(admin, BAN_USER, seller.getUserName()));

        assertTrue(seller.isBanned());
        assertEquals(CANCELED, pending.getStatus());
        assertEquals(CANCELED, approved.getStatus());
        assertCanceledAndRefunded(running, task);
    }

    @Test
    void sellerCancellationRefundsLeaderAndCancelsTimer() throws Exception {
        Auction auction = withLeader();
        ScheduledFuture<?> task = scheduleClose(auction);

        assertEquals(SUCCESS, request(seller, CANCEL_AUCTION, auction.getAuctionId()));

        assertCanceledAndRefunded(auction, task);
    }
}
