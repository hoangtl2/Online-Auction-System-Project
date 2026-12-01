package com.auction.server;

import com.auction.model.Admin;
import com.auction.model.Bidder;
import com.auction.protocol.ActionType;
import com.auction.protocol.Request;
import com.auction.protocol.StatusType;
import com.auction.utils.UserManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClientHandlerAuthorizationTest {
    private final UserManager users = UserManager.getInstance();
    private final ClientHandler connection = new ClientHandler(null);
    private final String username = "auth-test";

    @AfterEach
    void removeTestAccount() {
        users.removeUser(username);
    }

    private StatusType request(ActionType action, Object payload) {
        return connection.processRequest(new Request(action, payload)).getStatus();
    }

    private Bidder loginBidder() {
        Bidder user = new Bidder(username, "pass", "bidder@example.com", 100);
        users.addUser(user);
        assertEquals(StatusType.SUCCESS, request(ActionType.LOGIN, username + "|pass"));
        return user;
    }

    @Test
    void guestCannotUseWalletOrReadUsers() {
        assertEquals(StatusType.ERROR, request(ActionType.DEPOSIT, "bidder|10"));
        assertEquals(StatusType.ERROR, request(ActionType.GET_USER_LIST, null));
    }

    @Test
    void bidderCannotModerateOrChangeAnotherAccount() {
        loginBidder();
        assertEquals(StatusType.ERROR, request(ActionType.APPROVE_AUCTION, "auction"));
        assertEquals(StatusType.ERROR, request(ActionType.UPDATE_PROFILE, "seller|other@example.com|"));
        assertEquals(StatusType.ERROR, request(ActionType.WITHDRAW, "seller|10"));
    }

    @Test
    void unbanningRequiresFreshLoginOnEveryConnection() {
        Bidder user = loginBidder();
        ClientHandler second = new ClientHandler(null);
        assertEquals(StatusType.SUCCESS, second.processRequest(new Request(ActionType.LOGIN, username + "|pass")).getStatus());
        user.setBanned(true);
        user.setBanned(false);
        assertEquals(StatusType.ERROR, request(ActionType.GET_AUCTION_LIST, null));
        assertEquals(StatusType.ERROR, second.processRequest(new Request(ActionType.GET_AUCTION_LIST, null)).getStatus());
        assertEquals(StatusType.SUCCESS, request(ActionType.LOGIN, username + "|pass"));
    }

    @Test
    void adminAccessEndsOnLogoutOrFailedLogin() {
        users.addUser(new Admin(username, "pass", "admin@example.com", "ADMIN"));
        assertEquals(StatusType.SUCCESS, request(ActionType.LOGIN, username + "|pass"));
        assertEquals(StatusType.SUCCESS, request(ActionType.GET_USER_LIST, null));
        assertEquals(StatusType.SUCCESS, request(ActionType.LOGOUT, null));
        assertEquals(StatusType.ERROR, request(ActionType.GET_USER_LIST, null));
        assertEquals(StatusType.SUCCESS, request(ActionType.LOGIN, username + "|pass"));
        assertEquals(StatusType.ERROR, request(ActionType.LOGIN, username + "|wrong"));
        assertEquals(StatusType.ERROR, request(ActionType.GET_USER_LIST, null));
    }

    @Test
    void adminRegistrationRequiresServerInvitation() {
        assertFalse(users.register(username, "pass", "admin@example.com", "Admin"));
        assertNull(users.getUser(username));
    }
}
