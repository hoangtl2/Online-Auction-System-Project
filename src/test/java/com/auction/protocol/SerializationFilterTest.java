package com.auction.protocol;

import com.auction.dao.FileDataManager;
import com.auction.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class SerializationFilterTest {
    private static byte[] serialize(Object value) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        }
        return bytes.toByteArray();
    }

    private static Object deserialize(byte[] bytes) throws IOException, ClassNotFoundException {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            SerializationFilter.apply(in);
            return in.readObject();
        }
    }

    private static Object roundTrip(Object value) throws Exception {
        return deserialize(serialize(value));
    }

    private static Object requestPayload(ActionType action, Object payload) throws Exception {
        Request copy = assertInstanceOf(Request.class, roundTrip(new Request(action, payload)));
        assertEquals(action, copy.getAction());
        return copy.getPayload();
    }

    private static Object responseData(Object data) throws Exception {
        Response copy = assertInstanceOf(Response.class, roundTrip(new Response(StatusType.SUCCESS, "ok", data)));
        assertEquals(StatusType.SUCCESS, copy.getStatus());
        assertEquals("ok", copy.getMessage());
        return copy.getData();
    }

    private static Auction auction(Item item, Seller seller) {
        LocalDateTime now = LocalDateTime.now();
        return new Auction(item, seller, now.minusHours(1), now.plusHours(1));
    }

    private static Auction auctionWithBid() throws Exception {
        Seller seller = new Seller("seller", "pass", "seller@example.com");
        Bidder bidder = new Bidder("buyer", "pass", "buyer@example.com", 1000);
        Auction auction = auction(new Electronics("Phone", "New", 100, "Brand", 12), seller);
        auction.setStatus(AuctionStatus.RUNNING);
        auction.processBid(new BidTransaction(auction, bidder, 150));
        return auction;
    }

    @Test
    void requestsPreserveActionsAndPayloads() throws Exception {
        BidPayload bid = assertInstanceOf(BidPayload.class,
                requestPayload(ActionType.PLACE_BID, new BidPayload("a1", "buyer", 150)));
        assertEquals("a1", bid.getAuctionId());
        assertEquals("buyer", bid.getUsername());
        assertEquals(150, bid.getBidAmount());

        AutoBidPayload auto = assertInstanceOf(AutoBidPayload.class,
                requestPayload(ActionType.SET_AUTOBID, new AutoBidPayload("a1", "b1", 300, 10, true)));
        assertEquals("a1", auto.getAuctionId());
        assertEquals("b1", auto.getBidderId());
        assertEquals(300, auto.getMaxAmount());
        assertEquals(10, auto.getIncrementAmount());
        assertTrue(auto.isEnable());

        var update = new ProfileUpdatePayload("buyer", "new@example.com", "old", "new");
        assertEquals(update, requestPayload(ActionType.UPDATE_PROFILE, update));

        Auction original = auctionWithBid();
        Auction copy = assertInstanceOf(Auction.class, requestPayload(ActionType.CREATE_AUCTION, original));
        assertEquals(AuctionView.of(original), AuctionView.of(copy));
    }

    @Test
    void responsesPreserveAuctionBidsAndAccountHistory() throws Exception {
        Auction auction = auctionWithBid();
        AuctionView view = AuctionView.of(auction);
        assertEquals(1, view.bids().size());
        assertEquals(view, responseData(view));

        AccountSummary summary = AccountSummary.of(auction.getHighestBidder());
        assertEquals(summary, responseData(summary));
        var wallet = new WalletTransaction(WalletTransaction.Type.DEPOSIT, 1000, 1000);
        var earning = new AuctionEarning("a2", "Print", "b2", 80, 1080, "PAID");
        var bid = new AccountProfile.PersonalBid(view, 150, view.bids().get(0).time());
        var profile = new AccountProfile(summary, 930, 150, List.of(wallet), List.of(earning), List.of(bid));
        AccountProfile copy = assertInstanceOf(AccountProfile.class, responseData(profile));
        assertEquals(summary, copy.account());
        assertEquals(wallet.getTimestamp(), copy.wallet().get(0).getTimestamp());
        assertEquals(earning.getAmount(), copy.earnings().get(0).getAmount());
        assertEquals(profile.bids(), copy.bids());
    }

    @Test
    void responsesAllowBothImmutableListImplementations() throws Exception {
        for (List<String> list : List.of(List.of("one"), List.of("one", "two", "three"))) {
            Object copy = responseData(list);
            assertEquals(list, copy);
            assertEquals(list.getClass(), copy.getClass());
        }
    }

    @Test
    void auctionStoragePreservesItemTypesAndSharedBidReferences() throws Exception {
        Auction first = auctionWithBid();
        first.registerAutoBid(first.getHighestBidder(), 300, 10);
        Seller seller = first.getSeller();
        ArrayList<Auction> auctions = new ArrayList<>(List.of(first,
                auction(new Art("Print", "Signed", 50, "Artist", 2020), seller),
                auction(new Vehicle("Car", "Used", 500, "Electric", 1200), seller)));

        List<?> copy = assertInstanceOf(ArrayList.class, roundTrip(auctions));
        assertEquals(3, copy.size());
        Auction restored = assertInstanceOf(Auction.class, copy.get(0));
        assertInstanceOf(Electronics.class, restored.getItem());
        assertInstanceOf(Art.class, ((Auction) copy.get(1)).getItem());
        assertInstanceOf(Vehicle.class, ((Auction) copy.get(2)).getItem());
        assertEquals(seller.getId(), restored.getSeller().getId());
        BidTransaction bid = restored.getBidHistory().get(0);
        assertSame(restored, bid.getAuction());
        AutoBidRule rule = restored.getAutoBidRules().get(0);
        assertSame(bid.getBidder(), rule.getBidder());
        assertEquals(300, rule.getMaxBid());
    }

    @Test
    void userStoragePreservesRolesAndConcurrentHistory() throws Exception {
        Auction auction = auctionWithBid();
        ArrayList<User> users = new ArrayList<>(List.of(auction.getHighestBidder(), auction.getSeller(),
                new Admin("admin", "pass", "admin@example.com", "ADMIN")));
        List<?> copy = assertInstanceOf(ArrayList.class, roundTrip(users));
        assertEquals(3, copy.size());
        Bidder bidder = assertInstanceOf(Bidder.class, copy.get(0));
        assertInstanceOf(CopyOnWriteArrayList.class, bidder.getTransactionHistory());
        assertSame(bidder, bidder.getTransactionHistory().get(0).getBidder());
        assertInstanceOf(Seller.class, copy.get(1));
        assertInstanceOf(Admin.class, copy.get(2));
    }

    private static void assertRejected(Object value) throws IOException {
        byte[] bytes = serialize(value);
        assertThrows(InvalidClassException.class, () -> deserialize(bytes), value.getClass().getName());
    }

    @Test
    void rejectsNonAllowlistedJdkClasses() throws IOException {
        assertRejected(new PriorityQueue<>());
        assertRejected(new File("blocked"));
        assertRejected(URI.create("https://example.com"));
        assertRejected(new Date(0));
    }

    @Test
    void rejectsArraysAboveLimit() throws Exception {
        assertArrayEquals(new byte[50_000], (byte[]) roundTrip(new byte[50_000]));
        assertRejected(new byte[50_001]);
    }

    @Test
    void rejectsDeeplyNestedLists() throws IOException {
        Object nested = "leaf";
        for (int i = 0; i < 35; i++) {
            ArrayList<Object> parent = new ArrayList<>();
            parent.add(nested);
            nested = parent;
        }
        assertRejected(nested);
    }

    @Test
    void fileDataManagerBacksUpAndRemovesRejectedFile(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("blocked.dat");
        try (ObjectOutputStream out = new ObjectOutputStream(Files.newOutputStream(file))) {
            out.writeObject(new File("blocked"));
        }
        byte[] original = Files.readAllBytes(file);
        assertNull(FileDataManager.loadFromFile(file.toString()));
        assertTrue(Files.notExists(file));
        assertArrayEquals(original, Files.readAllBytes(directory.resolve("blocked.dat.bak")));
    }
}
