package com.auction.protocol;

import com.auction.model.*;
import java.io.Serializable;

public record AccountSummary(String id, String username, String email, Role role, boolean banned)
        implements Serializable {
    public enum Role { ADMIN, SELLER, BIDDER }

    public static AccountSummary of(User user) {
        Role role = user instanceof Admin ? Role.ADMIN : user instanceof Seller ? Role.SELLER : Role.BIDDER;
        return new AccountSummary(user.getId(), user.getUserName(), user.getEmail(), role, user.isBanned());
    }

    public User toUser() {
        User user = switch (role) {
            case ADMIN -> new Admin(username, "", email, "ADMIN");
            case SELLER -> new Seller(username, "", email);
            case BIDDER -> new Bidder(username, "", email, 0);
        };
        user.setId(id);
        user.setPassWord(null);
        user.setBanned(banned);
        return user;
    }
}
