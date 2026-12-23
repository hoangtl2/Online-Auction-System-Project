package com.auction.utils;

import com.auction.exception.AuthenticationException;
import com.auction.model.Admin;
import com.auction.model.Bidder;
import com.auction.model.Seller;
import com.auction.model.User;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public class UserManager {
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static volatile UserManager instance;
    private final Map<String, User> users = new ConcurrentHashMap<>();

    private UserManager() {
        // Tài khoản mặc định để test
        users.put("bidder", new Bidder("bidder", "123456", "bidder@gmail.com", 50_000_000.0));
        users.put("seller", new Seller("seller", "123456", "seller@gmail.com"));
    }

    public static UserManager getInstance() {
        if (instance == null) {
            synchronized (UserManager.class) {
                if (instance == null) {
                    instance = new UserManager();
                }
            }
        }
        return instance;
    }

    public static boolean isValidEmail(String email) {
        return email != null && !email.isBlank() && !email.contains("|") && EMAIL_PATTERN.matcher(email).matches();
    }

    public static String validateRegistration(String username, String password, String email) {
        if (username == null || username.isBlank() || username.length() < 3 || username.contains("|")
                || !username.equals(username.trim()) || username.chars().anyMatch(Character::isWhitespace)) {
            return "Tên đăng nhập phải có ít nhất 3 ký tự, không chứa khoảng trắng hoặc dấu |.";
        }
        if (password == null || password.length() < 4) {
            return "Mật khẩu phải có ít nhất 4 ký tự.";
        }
        if (!isValidEmail(email)) return "Email không hợp lệ.";
        return null;
    }

    // Xử lý đăng nhập với exception handling
    public boolean authenticate(String username, String password) throws AuthenticationException {
        User user = users.get(username);
        if (user == null) {
            throw new AuthenticationException("Tài khoản '" + username + "' không tồn tại!");
        }
        // Fix #13: Chặn tài khoản bị ban đăng nhập
        if (user.isBanned()) {
            throw new AuthenticationException("Tài khoản '" + username + "' đã bị khóa bởi Admin!");
        }
        return user.login(password);
    }

    /**
     * Đăng ký tài khoản với role cụ thể.
     * - Bidder: nhận 10,000$ khởi đầu.
     * - Seller: dùng ngay, không cần duyệt.
     */
    public boolean register(String username, String password, String email, String role) {
        return register(username, password, email, role, null);
    }

    /**
     * Overload hỗ trợ đăng ký Admin có mã xác nhận.
     * adminCode chỉ cần thiết khi role = "Admin".
     */
    public boolean register(String username, String password, String email, String role, String adminCode) {
        if (validateRegistration(username, password, email) != null) return false;
        User user;
        if ("Admin".equalsIgnoreCase(role)) {
            String invitation = System.getenv("AUCTION_ADMIN_INVITE_CODE");
            if (invitation == null || invitation.isBlank() || !invitation.equals(adminCode)) return false;
            user = new Admin(username, password, email, "ADMIN");
        } else if ("Seller".equalsIgnoreCase(role)) {
            user = new Seller(username, password, email);
        } else if ("Bidder".equalsIgnoreCase(role)) {
            user = new Bidder(username, password, email, 10000.0);
        } else {
            return false;
        }
        return users.putIfAbsent(username, user) == null;
    }

    // Tương thích ngược (mặc định là Bidder)
    public boolean register(String username, String password, String email) {
        return register(username, password, email, "Bidder", null);
    }

    public User getUser(String username) {
        return users.get(username);
    }

    public User getUserById(String userId) {
        for (User user : users.values()) {
            if (user.getId().equals(userId)) {
                return user;
            }
        }
        return null;
    }

    public void addUser(User user) {
        users.put(user.getUserName(), user);
    }

    public boolean removeUser(String username) {
        return users.remove(username) != null;
    }

    public List<User> getAllUsers() {
        return new ArrayList<>(users.values());
    }

    public void restoreUsers(List<User> loadedUsers) {
        users.clear();
        for (User user : loadedUsers) {
            users.put(user.getUserName(), user);
        }
    }
}