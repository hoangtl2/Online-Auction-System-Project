package com.auction.utils;

import com.auction.dao.IAuctionDAO;
import com.auction.model.Auction;
import com.auction.model.Electronics;
import com.auction.model.Item;
import com.auction.model.Seller;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuctionManagerTest {

    @Mock
    private IAuctionDAO mockAuctionDAO;

    private AuctionManager auctionManager;

    @BeforeEach
    void setUp() {
        auctionManager = AuctionManager.getInstance();
        auctionManager.setAuctionDAO(mockAuctionDAO);
    }

    @AfterEach
    void tearDown() {
        AuctionManager.getInstance().setAuctionDAO(null);
    }

    private final Seller owner = new Seller("owner", "pass", "owner@example.com");
    private final LocalDateTime tomorrow = LocalDateTime.now().plusDays(1);

    private void assertInvalid(String name, double price, LocalDateTime start, LocalDateTime end) {
        Item item = new Electronics(name, "Desc", price, "Brand", 12);
        assertThrows(IllegalArgumentException.class,
                () -> auctionManager.createAuction(item, owner, start, end));
        verifyNoInteractions(mockAuctionDAO);
    }

    @Test
    void rejectsMissingItemName() {
        assertInvalid(null, 100, tomorrow, tomorrow.plusHours(1));
        assertInvalid("   ", 100, tomorrow, tomorrow.plusHours(1));
    }

    @Test
    void rejectsNonPositiveAndNonFinitePrices() {
        for (double price : new double[]{0, -100.0, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertInvalid("Laptop", price, tomorrow, tomorrow.plusHours(1));
        }
    }

    @Test
    void rejectsEndAtOrBeforeStart() {
        assertInvalid("Laptop", 100, tomorrow, tomorrow);
        assertInvalid("Laptop", 100, tomorrow, tomorrow.minusHours(1));
    }

    @Test
    void rejectsPastEndEvenWhenAfterStart() {
        assertInvalid("Laptop", 100, tomorrow.minusDays(3), tomorrow.minusDays(2));
    }

    @Test
    void throwsWhenSaveFails() {
        Item item = new Electronics("Laptop", "Desc", 100, "Brand", 12);
        when(mockAuctionDAO.save(any(Auction.class))).thenReturn(false);

        assertThrows(IllegalStateException.class,
                () -> auctionManager.createAuction(item, owner, tomorrow, tomorrow.plusHours(1)));
        verify(mockAuctionDAO).save(any(Auction.class));
    }

    @Test
    void testCreateAuction() {
        Seller seller = new Seller("seller1", "123", "s@gmail.com");
        Item laptop = new Electronics("Macbook", "M3 Pro - 16GB RAM", 2000.0, "Apple", 12);
        LocalDateTime start = LocalDateTime.now();
        LocalDateTime end = start.plusDays(1);

        // ĐÃ SỬA LỖI 2: Hàm save() trong IGenericDAO trả về boolean chứ không phải void!
        when(mockAuctionDAO.save(any(Auction.class))).thenReturn(true);

        Auction createdAuction = auctionManager.createAuction(laptop, seller, start, end);

        assertNotNull(createdAuction);
        assertEquals("Macbook", createdAuction.getItem().getNameItem());
        verify(mockAuctionDAO, times(1)).save(any(Auction.class));
    }

    @Test
    void testGetAuctionById() {
        // ĐÃ SỬA LỖI 3: Tạo một Item giả thay vì truyền null để tránh văng NullPointerException ở constructor Auction
        Item dummyItem = new Electronics("Dummy", "Desc", 0.0, "Brand", 12);
        Seller dummySeller = new Seller("seller1", "123", "s@gmail.com");
        LocalDateTime start = LocalDateTime.now();
        LocalDateTime end = start.plusDays(1);
        Auction mockAuction = new Auction(dummyItem, dummySeller, start, end);

        when(mockAuctionDAO.findById("A123")).thenReturn(mockAuction);

        Auction result = auctionManager.getAuctionById("A123");

        assertNotNull(result);
        verify(mockAuctionDAO, times(1)).findById("A123");
    }
}