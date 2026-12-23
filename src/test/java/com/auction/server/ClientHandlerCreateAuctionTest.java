package com.auction.server;

import com.auction.dao.IAuctionDAO;
import com.auction.model.*;
import com.auction.protocol.*;
import com.auction.utils.AuctionManager;
import com.auction.utils.UserManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClientHandlerCreateAuctionTest {
    private final InMemoryAuctionDAO dao = new InMemoryAuctionDAO();
    private final ClientHandler connection = new ClientHandler(null);
    private final Seller seller = new Seller("create-seller", "pass", "seller@example.com");
    private final Bidder bidder = new Bidder("create-bidder", "pass", "bidder@example.com", 100);
    private final LocalDateTime start = LocalDateTime.now().plusDays(1);
    private final LocalDateTime end = start.plusHours(1);

    @BeforeEach
    void setUp() {
        AuctionManager.getInstance().setAuctionDAO(dao);
        UserManager.getInstance().addUser(seller);
        UserManager.getInstance().addUser(bidder);
    }

    @AfterEach
    void tearDown() {
        AuctionManager.getInstance().setAuctionDAO(null);
        UserManager.getInstance().removeUser(seller.getUserName());
        UserManager.getInstance().removeUser(bidder.getUserName());
    }

    private void login(User user) {
        Request request = new Request(ActionType.LOGIN, user.getUserName() + "|pass");
        assertEquals(StatusType.SUCCESS, connection.processRequest(request).getStatus());
    }

    private Auction auction(Seller owner, String name, double price, LocalDateTime from, LocalDateTime to) {
        return new Auction(new Electronics(name, "Desc", price, "Brand", 12), owner, from, to);
    }

    private Response create(Object payload) {
        return connection.processRequest(new Request(ActionType.CREATE_AUCTION, payload));
    }

    private void assertRejected(Object payload) {
        Response response = create(payload);
        assertEquals(StatusType.ERROR, response.getStatus());
        assertNotNull(response.getMessage());
        assertFalse(response.getMessage().isBlank());
        assertTrue(dao.findAll().isEmpty());
    }

    @Test
    void sellerReceivesSavedPendingAuctionInInventory() {
        login(seller);
        Response response = create(auction(seller, "Laptop", 100, start, end));

        assertEquals(StatusType.SUCCESS, response.getStatus());
        assertEquals("AUCTION_CREATED", response.getMessage());
        List<?> inventory = assertInstanceOf(List.class, response.getData());
        assertEquals(1, inventory.size());
        AuctionView view = assertInstanceOf(AuctionView.class, inventory.get(0));
        assertEquals(AuctionStatus.PENDING_APPROVAL, view.status());
        assertEquals(1, dao.findAll().size());
        Auction saved = dao.findById(view.id());
        assertNotNull(saved);
        assertEquals("Laptop", saved.getItem().getNameItem());
        assertEquals(seller.getId(), saved.getSeller().getId());
        assertEquals(AuctionView.of(saved), view);
    }

    @Test
    void rejectsMissingOrMalformedPayload() {
        login(seller);
        assertRejected(null);
        assertRejected("invalid");
    }

    @Test
    void rejectsSpoofedSeller() {
        login(seller);
        Seller other = new Seller("other", "pass", "other@example.com");
        assertRejected(auction(other, "Laptop", 100, start, end));
    }

    @Test
    void rejectsAuthenticatedBidder() {
        login(bidder);
        assertRejected(auction(seller, "Laptop", 100, start, end));
    }

    @Test
    void rejectsInvalidPrices() {
        login(seller);
        for (double price : new double[]{0, -100.0, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertRejected(auction(seller, "Laptop", price, start, end));
        }
    }

    @Test
    void rejectsBlankItemName() {
        login(seller);
        assertRejected(auction(seller, "   ", 100, start, end));
    }

    @Test
    void rejectsPastOrMisorderedEndTime() {
        login(seller);
        assertRejected(auction(seller, "Laptop", 100, start.minusDays(2), end.minusDays(2)));
        assertRejected(auction(seller, "Laptop", 100, start, start));
        assertRejected(auction(seller, "Laptop", 100, end, start));
    }

    private static class InMemoryAuctionDAO implements IAuctionDAO {
        private final List<Auction> auctions = new ArrayList<>();

        @Override
        public boolean save(Auction auction) {
            return auctions.add(auction);
        }

        @Override
        public List<Auction> findAll() {
            return List.copyOf(auctions);
        }

        @Override
        public Auction findById(String id) {
            return auctions.stream().filter(a -> a.getAuctionId().equals(id)).findFirst().orElse(null);
        }

        @Override
        public boolean update(Auction auction) {
            throw new AssertionError("Unexpected update");
        }

        @Override
        public boolean delete(String id) {
            throw new AssertionError("Unexpected delete");
        }
    }
}
