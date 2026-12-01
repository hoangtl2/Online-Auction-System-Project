package com.auction.utils;

import com.auction.model.User;
import com.auction.client.NetworkClient;
import com.auction.protocol.ActionType;
import com.auction.protocol.Request;

public class AppContext {
    // Biến static lưu trữ thông tin người dùng đang đăng nhập
    private static User currentUser;

    public static User getCurrentUser() {
        return currentUser;
    }

    public static void setCurrentUser(User user) {
        currentUser = user;
    }

    // Hàm gọi khi nhấn Đăng xuất
    public static void logout() {
        if (currentUser != null) {
            NetworkClient.getInstance().sendRequest(new Request(ActionType.LOGOUT, null));
        }
        currentUser = null;
    }
}