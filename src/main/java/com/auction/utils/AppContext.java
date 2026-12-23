package com.auction.utils;

import com.auction.model.User;
import com.auction.client.NetworkClient;
import com.auction.protocol.ActionType;
import com.auction.protocol.Request;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public class AppContext {
    public record AutoBidConfig(double maxBid, double increment) {}

    private static final ConcurrentHashMap<String, AutoBidConfig> autoBidConfigs = new ConcurrentHashMap<>();

    public static AutoBidConfig getAutoBidConfig(String auctionId) {
        return autoBidConfigs.get(auctionId);
    }

    public static void setAutoBidConfig(String auctionId, double maxBid, double increment) {
        autoBidConfigs.put(auctionId, new AutoBidConfig(maxBid, increment));
    }

    public static void clearAutoBidConfig(String auctionId) {
        autoBidConfigs.remove(auctionId);
    }

    // Biến static lưu trữ thông tin người dùng đang đăng nhập
    private static User currentUser;

    public static User getCurrentUser() {
        return currentUser;
    }

    public static void setCurrentUser(User user) {
        if (user == null || currentUser == null || !Objects.equals(currentUser.getUserName(), user.getUserName())) {
            autoBidConfigs.clear();
        }
        currentUser = user;
    }

    // Hàm gọi khi nhấn Đăng xuất
    public static void logout() {
        if (currentUser != null) {
            NetworkClient.getInstance().sendRequest(new Request(ActionType.LOGOUT, null));
        }
        setCurrentUser(null);
    }
}
