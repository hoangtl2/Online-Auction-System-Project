package com.auction.model;

import com.auction.exception.AuctionException;
import com.auction.exception.InvalidAuctionException;
import com.auction.exception.InsufficientBalanceException;

import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class Seller extends User implements Serializable {
    // ID phiên bản để tránh lỗi khi nâng cấp code sau này
    private static final long serialVersionUID = 1L;

    private float rating;
    private double balance;
    private int ratingCount;
    private float totalRatingScore;
    private List<Item> inventory;
    private List<WalletTransaction> walletHistory; // Lịch sử nạp/rút tiền
    private List<AuctionEarning> earningHistory;   // Lịch sử nhận tiền từ đấu giá

    public Seller(String userName, String passWord, String email) {
        super(userName, passWord, email);
        this.rating = 5.0f;
        this.ratingCount = 0;
        this.totalRatingScore = 0.0f;
        this.balance = 0.0;
        this.inventory     = new ArrayList<>();
        this.walletHistory  = new CopyOnWriteArrayList<>();
        this.earningHistory = new CopyOnWriteArrayList<>();
    }

    // Các chức năng, nghiệp vụ

    // Tạo auction trực tiếp qua AuctionManager (không cần item trong kho)
    public void createAuction(Item item, LocalDateTime start, LocalDateTime end) throws InvalidAuctionException {
        if (item == null) {
            throw new InvalidAuctionException("Lỗi: Sản phẩm không hợp lệ!");
        }
        System.out.println("Người bán " + this.getUserName() + " đang tạo phiên đấu giá cho sản phẩm: " + item.getNameItem());
        com.auction.utils.AuctionManager.getInstance().createAuction(item, this, start, end);
    }

    public void addItem(Item item) {
        this.inventory.add(item);
        System.out.println("Đã thêm thành công: " + item.getNameItem() + " vào kho hàng.");
    }

    public void removeItem(Item item) {
        if (this.inventory.remove(item)) {
            System.out.println("Đã xoá: " + item.getNameItem() + " khỏi kho hàng");
        } else {
            System.out.println("Không thể xoá vì món hàng không tồn tại trong kho");
        }
    }

    public void updateItem(Item item) {
        System.out.println("Đã cập nhật thông tin cho sản phẩm: " + item.getNameItem());
    }

    // Getter & Setter
    public float getRating() {
        return rating;
    }

    public void setRating(float rating) {
        this.rating = rating;
    }

    public synchronized double getBalance() {
        return balance;
    }

    public synchronized void setBalance(double balance) {
        this.balance = balance;
    }

    public synchronized WalletTransaction deposit(double amount) {
        String invalidAmount = "Số tiền nạp phải là số hữu hạn lớn hơn 0!";
        if (!Double.isFinite(amount) || amount <= 0) {
            throw new IllegalArgumentException(invalidAmount);
        }
        double normalized = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP).doubleValue();
        if (!Double.isFinite(normalized) || normalized <= 0) {
            throw new IllegalArgumentException(invalidAmount);
        }

        double sum = this.balance + normalized;
        if (!Double.isFinite(sum)) {
            throw new IllegalArgumentException("Số tiền nạp vượt quá giới hạn cho phép!");
        }
        double newBalance = BigDecimal.valueOf(this.balance).add(BigDecimal.valueOf(normalized))
                .setScale(2, RoundingMode.HALF_UP).doubleValue();
        if (!Double.isFinite(newBalance)) {
            throw new IllegalArgumentException("Số tiền nạp vượt quá giới hạn cho phép!");
        }

        this.balance = newBalance;
        WalletTransaction wt = new WalletTransaction(WalletTransaction.Type.DEPOSIT, normalized, newBalance);
        addWalletTransaction(wt);
        return wt;
    }

    public synchronized WalletTransaction withdraw(double amount) throws InsufficientBalanceException {
        String invalidAmount = "Số tiền rút phải là số hữu hạn lớn hơn 0!";
        if (!Double.isFinite(amount) || amount <= 0) {
            throw new IllegalArgumentException(invalidAmount);
        }
        double normalized = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP).doubleValue();
        if (!Double.isFinite(normalized) || normalized <= 0) {
            throw new IllegalArgumentException(invalidAmount);
        }
        if (this.balance < normalized) {
            throw new InsufficientBalanceException("Số dư không đủ để rút tiền!", this.balance, normalized);
        }

        double newBalance = BigDecimal.valueOf(this.balance).subtract(BigDecimal.valueOf(normalized))
                .setScale(2, RoundingMode.HALF_UP).doubleValue();
        this.balance = newBalance;
        WalletTransaction wt = new WalletTransaction(WalletTransaction.Type.WITHDRAW, normalized, newBalance);
        addWalletTransaction(wt);
        return wt;
    }

    public List<Item> getInventory() {
        return inventory;
    }

    public synchronized List<WalletTransaction> getWalletHistory() {
        if (walletHistory == null) walletHistory = new CopyOnWriteArrayList<>();
        return walletHistory;
    }
    public synchronized void addWalletTransaction(WalletTransaction wt) {
        if (walletHistory == null) walletHistory = new CopyOnWriteArrayList<>();
        walletHistory.add(0, wt);
    }

    /** Lịch sử nhận tiền từ các phiên đấu giá kết thúc thành công. */
    public List<AuctionEarning> getEarningHistory() {
        if (earningHistory == null) earningHistory = new CopyOnWriteArrayList<>();
        return earningHistory;
    }

    public void addEarning(AuctionEarning earning) {
        if (earningHistory == null) earningHistory = new CopyOnWriteArrayList<>();
        earningHistory.add(0, earning); // mới nhất lên đầu
    }
}
