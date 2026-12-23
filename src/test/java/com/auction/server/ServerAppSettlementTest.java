package com.auction.server;

import com.auction.dao.IAuctionDAO;
import com.auction.dao.impl.UserDAOImpl;
import com.auction.exception.AuctionFinishedException;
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
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ServerAppSettlementTest {
    private final Seller seller = new Seller("settlement-seller", "secret", "seller@example.test");
    private final Bidder bidder1 = new Bidder("settlement-first", "secret", "first@example.test", 500);
    private final Bidder bidder2 = new Bidder("settlement-second", "secret", "second@example.test", 500);
    private final Auction auction = new Auction(new Art("Print", "Signed", 100, "Artist", 2020),
            seller, LocalDateTime.now().minusHours(1), LocalDateTime.now().plusHours(1));
    private final Connection connection = new Connection();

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

        long count(String message) {
            return responses.stream().filter(response -> message.equals(response.getMessage())).count();
        }
    }

    @BeforeEach
    void setUp() {
        auction.setStatus(AuctionStatus.RUNNING);
        MemoryAuctionDAO dao = new MemoryAuctionDAO();
        dao.save(auction);
        AuctionManager.getInstance().setAuctionDAO(dao);
        ServerApp.setUserDAO(new UserDAOImpl() {
            @Override public boolean saveDataToFile() { return true; }
        });

        for (User user : List.of(seller, bidder1, bidder2)) {
            UserManager.getInstance().addUser(user);
        }
        Response login = connection.processRequest(new Request(ActionType.LOGIN, seller.getUserName() + "|secret"));
        assertEquals(StatusType.SUCCESS, login.getStatus());
        ServerApp.addClient(connection);
    }

    @AfterEach
    void tearDown() {
        ServerApp.cancelAutoClose(auction.getAuctionId());
        ServerApp.removeClient(connection);
        AuctionManager.getInstance().setAuctionDAO(null);
        ServerApp.setUserDAO(null);
        for (User user : List.of(seller, bidder1, bidder2)) {
            UserManager.getInstance().removeUser(user.getUserName());
        }
    }

    private void assertPaidOnce() {
        assertEquals(AuctionStatus.PAID, auction.getStatus());
        assertEquals(150, seller.getBalance());
        assertEquals(1, seller.getEarningHistory().size());
        AuctionEarning earning = seller.getEarningHistory().get(0);
        assertEquals("PAID", earning.getStatus());
        assertEquals(auction.getAuctionId(), earning.getAuctionId());
        assertEquals(150, earning.getAmount());
        assertEquals(1, connection.count("AUCTION_ENDED"));
        assertEquals(1, connection.count("SELLER_BALANCE_UPDATE|" + seller.getUserName()));
        assertEquals(1, connection.count("SELLER_EARNING_UPDATE|" + seller.getUserName()));
    }

    @Test
    void lateBidDoesNotBlockSettlementOfWinningBid() throws Exception {
        auction.processBid(new BidTransaction(auction, bidder1, 150));
        auction.setEndTime(LocalDateTime.now().minusMinutes(1));
        BidTransaction lateBid = new BidTransaction(auction, bidder2, 200);

        assertThrows(AuctionFinishedException.class, () -> auction.processBid(lateBid));
        assertEquals(AuctionStatus.RUNNING, auction.getStatus());
        assertSame(bidder1, auction.getHighestBidder());

        ServerApp.finishAuction(auction);
        assertPaidOnce();
    }

    @Test
    void staleTimerReschedulesCloseAfterAntiSnipingExtension() throws Exception {
        LocalDateTime originalEnd = LocalDateTime.now().plusSeconds(10);
        auction.setEndTime(originalEnd);
        auction.processBid(new BidTransaction(auction, bidder1, 150));
        assertEquals(originalEnd.plusSeconds(60), auction.getEndTime());

        ServerApp.finishAuction(auction);

        assertEquals(AuctionStatus.RUNNING, auction.getStatus());
        assertEquals(0, seller.getBalance());
        assertTrue(seller.getEarningHistory().isEmpty());
        assertTrue(connection.responses.isEmpty());
        // Inspect the timer without waiting for the extended auction to expire.
        var field = ServerApp.class.getDeclaredField("autoCloseTasks");
        field.setAccessible(true);
        Map<?, ?> tasks = (Map<?, ?>) field.get(null);
        ScheduledFuture<?> task = assertInstanceOf(ScheduledFuture.class, tasks.get(auction.getAuctionId()));
        assertFalse(task.isDone());
        assertTrue(task.getDelay(TimeUnit.SECONDS) > 60);
    }

    @Test
    void finishedAuctionWithWinnerIsRecoveredOnlyOnce() throws Exception {
        auction.processBid(new BidTransaction(auction, bidder1, 150));
        auction.setEndTime(LocalDateTime.now().minusMinutes(1));
        auction.setStatus(AuctionStatus.FINISHED);

        ServerApp.finishAuction(auction);
        assertPaidOnce();
        int messageCount = connection.responses.size();

        ServerApp.finishAuction(auction);
        assertPaidOnce();
        assertEquals(messageCount, connection.responses.size());
    }

    @Test
    void expiredAuctionWithoutBidsNotifiesSellerOnlyOnce() {
        auction.setEndTime(LocalDateTime.now().minusMinutes(1));

        ServerApp.finishAuction(auction);
        assertEquals(AuctionStatus.FINISHED, auction.getStatus());
        assertEquals(0, seller.getBalance());
        assertEquals(1, connection.count("AUCTION_NO_BUYER|" + seller.getUserName() + "|Print"));
        int messageCount = connection.responses.size();

        ServerApp.finishAuction(auction);
        assertEquals(AuctionStatus.FINISHED, auction.getStatus());
        assertEquals(0, seller.getBalance());
        assertEquals(messageCount, connection.responses.size());
    }

    @Test
    void settlementReplacesDeserializedSellerWithManagedAccount() throws Exception {
        Seller copy = new Seller(seller.getUserName(), "secret", seller.getEmail());
        auction.setSeller(copy);
        auction.processBid(new BidTransaction(auction, bidder1, 150));
        auction.setEndTime(LocalDateTime.now().minusMinutes(1));

        ServerApp.finishAuction(auction);

        assertSame(seller, auction.getSeller());
        assertEquals(0, copy.getBalance());
        assertPaidOnce();
    }
}
