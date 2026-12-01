package com.auction.client;

import com.auction.model.*;
import com.auction.protocol.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class NetworkClientPrivacyTest {
    @Test
    void displayRestoresPricesProductDetailsAndOwnerHistory() {
        Seller seller = new Seller("seller", "secret", "owner@example.test");
        AuctionEarning earning = new AuctionEarning("auction-id", "Watch", "winner", 90, 120, "PAID");
        seller.setBalance(120);
        seller.addEarning(earning);
        Response login = NetworkClient.forDisplay(new Response(StatusType.SUCCESS, "login", AccountProfile.of(seller)));
        Seller owner = assertInstanceOf(Seller.class, login.getData());
        assertNull(owner.getPassWord());
        assertEquals(120, owner.getBalance());
        assertEquals(List.of(earning), owner.getEarningHistory());

        Item item = new Electronics("Watch", "Watch description", 90, "Brand", 12);
        LocalDateTime start = LocalDateTime.now();
        Auction auction = new Auction(item, seller, start, start.plusHours(1));
        Response listing = NetworkClient.forDisplay(new Response(StatusType.SUCCESS, "list", List.of(AuctionView.of(auction))));
        Auction display = assertInstanceOf(Auction.class, ((List<?>) listing.getData()).get(0));
        assertEquals(auction.getId(), display.getId());
        assertEquals(90, display.getCurrentHighestBid());
        assertEquals(12, ((Electronics) display.getItem()).getWarrantyMonths());
        assertEquals(0, display.getSeller().getBalance());
        assertNull(display.getSeller().getEmail());
    }
}
