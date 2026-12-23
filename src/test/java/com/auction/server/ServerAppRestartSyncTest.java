package com.auction.server;

import com.auction.dao.IAuctionDAO;
import com.auction.dao.impl.UserDAOImpl;
import com.auction.model.Art;
import com.auction.model.Auction;
import com.auction.model.AuctionStatus;
import com.auction.model.BidTransaction;
import com.auction.model.Bidder;
import com.auction.model.Seller;
import com.auction.model.User;
import com.auction.utils.AuctionManager;
import com.auction.utils.UserManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ServerAppRestartSyncTest {
    private final UserManager users = UserManager.getInstance();
    private final List<String> testUsers = new ArrayList<>();
    private final IAuctionDAO auctions = new MemoryAuctionDAO();
    private UserDAOImpl dao;

    @BeforeEach
    void setUp() {
        AuctionManager.getInstance().setAuctionDAO(auctions);
        dao = new UserDAOImpl() {
            @Override
            public boolean saveDataToFile() {
                return true;
            }
        };
        ServerApp.setUserDAO(dao);
    }

    @AfterEach
    void tearDown() {
        AuctionManager.getInstance().setAuctionDAO(null);
        ServerApp.setUserDAO(null);
        testUsers.forEach(users::removeUser);
    }

    private void register(User user) {
        assertNull(users.getUser(user.getUserName()));
        testUsers.add(user.getUserName());
        users.addUser(user);
    }

    @Test
    void deleteRemovesManagedUserOnlyOnce() {
        Bidder user = new Bidder("restart_delete", "pass", "delete@example.com", 0);
        register(user);
        assertTrue(dao.delete(user.getId()));
        assertNull(users.getUser(user.getUserName()));
        assertFalse(dao.delete(user.getId()));
    }

    @Test
    void persistedAutoBidRefundsLeaderAndDebitsNewLeader() throws Exception {
        Restart state = restart();
        Auction auction = state.auction();
        assertEquals(800, state.bidder1().getBalance());
        assertEquals(1000, state.bidder2().getBalance());

        auction.triggerAutoBidsPublic();

        assertSame(state.bidder2(), auction.getHighestBidder());
        assertEquals(250, auction.getCurrentHighestBid());
        assertEquals(1000, state.bidder1().getBalance());
        assertEquals(750, state.bidder2().getBalance());
        assertSame(auction, state.bidder2().getTransactionHistory().get(0).getAuction());
    }

    @Test
    void cancellationRefundsPersistedLeader() throws Exception {
        Restart state = restart();
        assertEquals(800, state.bidder1().getBalance());
        state.auction().refundOnCancel();
        assertEquals(1000, state.bidder1().getBalance());
    }

    @Test
    void settlementCreditsManagedSellerAndUpdatesBidderHistory() throws Exception {
        Restart state = restart();
        state.auction().setStatus(AuctionStatus.FINISHED);
        state.auction().settleAuction();

        assertEquals(200, state.seller().getBalance());
        assertEquals(800, state.bidder1().getBalance());
        assertEquals(AuctionStatus.PAID, state.bidder1().getTransactionHistory().get(0).getAuction().getStatus());
    }

    private record Restart(Auction auction, Seller seller, Bidder bidder1, Bidder bidder2) {}

    private Restart restart() throws Exception {
        Seller seller = new Seller("restart_seller", "pass", "seller@example.com");
        Bidder bidder1 = new Bidder("restart_first", "pass", "first@example.com", 1000);
        Bidder bidder2 = new Bidder("restart_second", "pass", "second@example.com", 1000);
        LocalDateTime now = LocalDateTime.now();
        Auction auction = new Auction(new Art("Painting", "Oil", 100, "Artist", 2020),
                seller, now.minusMinutes(1), now.plusHours(1));
        auction.setStatus(AuctionStatus.RUNNING);
        auction.processBid(new BidTransaction(auction, bidder1, 200));
        auction.registerAutoBid(bidder2, 400, 50);

        // Separate streams reproduce the independent object graphs in the two data files.
        List<?> loadedUsers = roundTrip(List.of(seller, bidder1, bidder2));
        Auction loaded = (Auction) roundTrip(List.of(auction)).get(0);
        Seller owner = (Seller) loadedUsers.get(0);
        Bidder first = (Bidder) loadedUsers.get(1);
        Bidder second = (Bidder) loadedUsers.get(2);
        assertNotSame(owner, loaded.getSeller());
        assertNotSame(first, loaded.getHighestBidder());
        assertNotSame(second, loaded.getAutoBidRules().get(0).getBidder());
        assertNotSame(first, loaded.getBidHistory().get(0).getBidder());
        assertNotSame(loaded, first.getTransactionHistory().get(0).getAuction());

        register(owner);
        register(first);
        register(second);
        assertTrue(auctions.save(loaded));
        ServerApp.rebindLoadedReferences();

        assertSame(owner, users.getUser(owner.getUserName()));
        assertSame(first, users.getUser(first.getUserName()));
        assertSame(second, users.getUser(second.getUserName()));
        assertSame(owner, loaded.getSeller());
        assertSame(first, loaded.getHighestBidder());
        assertSame(second, loaded.getAutoBidRules().get(0).getBidder());
        assertSame(first, loaded.getBidHistory().get(0).getBidder());
        assertSame(loaded, loaded.getBidHistory().get(0).getAuction());
        assertSame(first, first.getTransactionHistory().get(0).getBidder());
        assertSame(loaded, first.getTransactionHistory().get(0).getAuction());
        return new Restart(loaded, owner, first, second);
    }

    private static List<?> roundTrip(List<?> values) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(values);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (List<?>) in.readObject();
        }
    }

    private static class MemoryAuctionDAO implements IAuctionDAO {
        private final Map<String, Auction> data = new HashMap<>();

        @Override
        public boolean save(Auction auction) {
            return data.putIfAbsent(auction.getAuctionId(), auction) == null;
        }

        @Override
        public boolean update(Auction auction) {
            return data.replace(auction.getAuctionId(), auction) != null;
        }

        @Override
        public boolean delete(String id) {
            return data.remove(id) != null;
        }

        @Override
        public Auction findById(String id) {
            return data.get(id);
        }

        @Override
        public List<Auction> findAll() {
            return List.copyOf(data.values());
        }
    }
}
