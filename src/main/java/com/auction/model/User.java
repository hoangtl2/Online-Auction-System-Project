package com.auction.model;

import org.mindrot.jbcrypt.BCrypt;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

public abstract class User extends Entity implements Serializable {
    // ID phiên bản để tránh lỗi khi nâng cấp code sau này
    private static final long serialVersionUID = 1L;

    // Fields
    private String userName, email;
    private String passWord;
    private volatile boolean isBanned;
    private transient volatile long sessionVersion;

    // Constructor
    public User(String userName, String passWord, String email){
        super();    // Tự gọi để sinh ra id
        this.userName = userName;
        if (passWord == null || passWord.isEmpty()) {
            this.passWord = null;
        } else {
            this.passWord = hashPassword(passWord);
        }
        this.email = email;
    }

    private static String hashPassword(String plainPassword) {
        if (plainPassword == null || plainPassword.isEmpty()) {
            throw new IllegalArgumentException("Mật khẩu không được để trống!");
        }
        return BCrypt.hashpw(plainPassword, BCrypt.gensalt(10));
    }

    // Chỉ dùng để xác minh mật khẩu từ các tệp .dat cũ.
    private static String legacySha256(String plainPassword) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hashedBytes = md.digest(plainPassword.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(hashedBytes);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 algorithm not available", e);
        }
    }

    // Public wrapper để Controller/Server có thể hash password khi đổi mật khẩu
    public String hashPasswordPublic(String plainPassword) {
        return hashPassword(plainPassword);
    }

    public synchronized boolean verifyPassword(String plainPassword) {
        if (plainPassword == null || plainPassword.isEmpty()
                || this.passWord == null || this.passWord.isEmpty()) {
            return false;
        }
        if (this.passWord.startsWith("$2a$") || this.passWord.startsWith("$2b$")
                || this.passWord.startsWith("$2y$")) {
            try {
                return BCrypt.checkpw(plainPassword, this.passWord);
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
        if (!MessageDigest.isEqual(this.passWord.getBytes(StandardCharsets.UTF_8),
                legacySha256(plainPassword).getBytes(StandardCharsets.UTF_8))) {
            return false;
        }
        this.passWord = hashPassword(plainPassword);
        return true;
    }

    public synchronized boolean login(String pass) throws com.auction.exception.AuthenticationException {
        if (this.isBanned) {
            throw new com.auction.exception.AuthenticationException("Tài khoản '" + this.userName + "' đã bị khóa!");
        }
        if (!verifyPassword(pass)) {
            throw new com.auction.exception.AuthenticationException("Sai mật khẩu cho tài khoản '" + this.userName + "'!");
        }
        return true;
    }

    public synchronized void changePassword(String newPlainPassword) {
        this.passWord = hashPassword(newPlainPassword);
        this.sessionVersion++;
    }

    // Hàm đăng xuất
    public void logout(){
        //Tạm thời in ra thông báo
        //Controller sẽ gọi hàm này để ngắt kết nối của người dùng
        System.out.println("Đã đăng xuất tài khoản: " + this.userName);
    }
    // Getter & Setters
    public String getUserName() {
        return userName;
    }

    public void setUserName(String userName) {
        this.userName = userName;
    }

    public boolean isBanned() {
        return isBanned;
    }

    public long getSessionVersion() {
        return sessionVersion;
    }

    public synchronized void setBanned(boolean banned) {
        if (banned && !isBanned) sessionVersion++;
        isBanned = banned;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPassWord() {
        return passWord;
    }

    public void setPassWord(String passWord) {
        this.passWord = passWord;
    }
}
