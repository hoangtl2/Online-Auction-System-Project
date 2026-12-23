package com.auction.controller;

import com.auction.model.*;
import com.auction.utils.AppContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static com.auction.controller.AuctionDetailController.*;
import static org.junit.jupiter.api.Assertions.*;

class AuctionDetailLogicTest {
    private final Bidder bidder = new Bidder("alice", "secret", "alice@example.test", 900);
    private final Bidder other = new Bidder("bob", "secret", "bob@example.test", 800);
    private final Auction auction = new Auction(new Art("Print", "Signed", 20, "Artist", 2020),
            new Seller("seller", "secret", "seller@example.test"),
            LocalDateTime.now().minusHours(1), LocalDateTime.now().plusHours(1));

    @AfterEach
    void resetContext() {
        AppContext.setCurrentUser(null);
    }

    @Test
    void onlyRunningAndOpenAuctionsAcceptBids() {
        assertFalse(isActiveForBidding(null));
        for (AuctionStatus status : List.of(AuctionStatus.RUNNING, AuctionStatus.OPEN)) {
            auction.setStatus(status);
            assertTrue(isActiveForBidding(auction), status.name());
        }
        for (AuctionStatus status : List.of(AuctionStatus.PENDING_APPROVAL, AuctionStatus.APPROVED,
                AuctionStatus.REJECTED, AuctionStatus.FINISHED, AuctionStatus.PAID, AuctionStatus.CANCELED)) {
            auction.setStatus(status);
            assertFalse(isActiveForBidding(auction), status.name());
        }
    }

    @Test
    void onlyTheLeaderCanReuseTheCurrentBidForARaise() throws Exception {
        auction.setStatus(AuctionStatus.RUNNING);
        assertEquals(0.0, effectiveAvailableBalance(auction, null));
        assertEquals(bidder.getBalance(), effectiveAvailableBalance(auction, bidder));

        auction.processBid(new BidTransaction(auction, bidder, 50));
        assertEquals(other.getBalance(), effectiveAvailableBalance(auction, other));
        assertEquals(bidder.getBalance() + auction.getCurrentHighestBid(),
                effectiveAvailableBalance(auction, bidder));
    }

    @Test
    void participationSurvivesBeingOutbid() throws Exception {
        auction.setStatus(AuctionStatus.RUNNING);
        auction.processBid(new BidTransaction(auction, bidder, 50));
        assertFalse(hasParticipated(null, bidder));
        assertFalse(hasParticipated(auction, null));
        assertFalse(hasParticipated(auction, other));

        auction.processBid(new BidTransaction(auction, other, 100));
        assertEquals(other.getUserName(), auction.getHighestBidder().getUserName());
        assertTrue(hasParticipated(auction, bidder));
    }

    @Test
    void recognizesAutoBidErrorsAndExtractsTheReason() {
        assertTrue(isAutoBidErrorMessage("AUTOBID_ERROR"));
        assertTrue(isAutoBidErrorMessage("AUTOBID_ERROR: Số dư không đủ"));
        assertTrue(isAutoBidErrorMessage("AUTOBID_ERROR: Phiên chưa mở"));
        assertFalse(isAutoBidErrorMessage(null));
        assertFalse(isAutoBidErrorMessage("AUTOBID_OK"));
        assertFalse(isAutoBidErrorMessage("Đặt giá thất bại"));
        assertEquals("Giá tối đa quá thấp", formatAutoBidError("AUTOBID_ERROR: Giá tối đa quá thấp"));
    }

    @Test
    void clearsOnlyTheSelectedAuctionConfig() {
        AppContext.setCurrentUser(bidder);
        AppContext.setAutoBidConfig("a", 500, 10);
        AppContext.setAutoBidConfig("b", 300, 5);
        assertEquals(new AppContext.AutoBidConfig(500, 10), AppContext.getAutoBidConfig("a"));

        AppContext.clearAutoBidConfig("a");
        assertNull(AppContext.getAutoBidConfig("a"));
        assertEquals(new AppContext.AutoBidConfig(300, 5), AppContext.getAutoBidConfig("b"));
    }

    @Test
    void switchingUsersClearsAutoBidConfigs() {
        AppContext.setCurrentUser(bidder);
        AppContext.setAutoBidConfig("a", 500, 10);
        AppContext.setCurrentUser(other);
        assertNull(AppContext.getAutoBidConfig("a"));
    }

    @Test
    void clearingCurrentUserClearsAutoBidConfigs() {
        AppContext.setCurrentUser(bidder);
        AppContext.setAutoBidConfig("a", 500, 10);
        AppContext.setCurrentUser(null);
        assertNull(AppContext.getAutoBidConfig("a"));
    }
}
