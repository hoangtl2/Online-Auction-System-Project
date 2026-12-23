package com.auction.server;

import com.auction.dao.impl.UserDAOImpl;
import com.auction.exception.AuthenticationException;
import com.auction.model.Bidder;
import com.auction.model.User;
import com.auction.protocol.ActionType;
import com.auction.protocol.ProfileUpdatePayload;
import com.auction.protocol.Request;
import com.auction.protocol.Response;
import com.auction.protocol.StatusType;
import com.auction.utils.UserManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static com.auction.protocol.ActionType.*;
import static com.auction.protocol.StatusType.ERROR;
import static com.auction.protocol.StatusType.SUCCESS;
import static org.junit.jupiter.api.Assertions.*;

class ClientHandlerAuthSecurityTest {
    private static final String EMAIL = "user@example.com";
    private final UserManager users = UserManager.getInstance();
    private final AtomicInteger saves = new AtomicInteger();
    private final ClientHandler session1 = new ClientHandler(null);
    private final ClientHandler session2 = new ClientHandler(null);
    private Set<String> existingUsers;

    private Set<String> usernames() {
        return users.getAllUsers().stream().map(User::getUserName).collect(Collectors.toSet());
    }

    @BeforeEach
    void isolateAccounts() {
        existingUsers = usernames();
        ServerApp.setUserDAO(new UserDAOImpl() {
            @Override
            public boolean saveDataToFile() {
                saves.incrementAndGet();
                return true;
            }
        });
    }

    @AfterEach
    void cleanUp() {
        ServerApp.setUserDAO(null);
        usernames().stream().filter(name -> !existingUsers.contains(name)).forEach(users::removeUser);
    }

    private User addUser(String password) {
        assertNull(users.getUser("user"));
        User user = new Bidder("user", password, EMAIL, 0);
        users.addUser(user);
        return user;
    }

    private StatusType request(ClientHandler session, ActionType action, Object payload) {
        return session.processRequest(new Request(action, payload)).getStatus();
    }

    @Test
    void bcryptUsesUniqueSaltsAndRejectsInvalidPasswords() {
        User first = addUser("same123");
        User second = new Bidder("other", "same123", "other@example.com", 0);
        assertNotEquals(first.getPassWord(), second.getPassWord());
        for (User user : List.of(first, second)) {
            assertTrue(user.getPassWord().startsWith("$2a$"));
            assertTrue(user.verifyPassword("same123"));
            assertFalse(user.verifyPassword("wrong"));
            assertFalse(user.verifyPassword(""));
            assertFalse(user.verifyPassword(null));
        }
    }

    @Test
    void displayUserCannotLogIn() {
        User display = addUser("");
        assertThrows(AuthenticationException.class, () -> display.login(""));
        assertEquals(ERROR, request(session1, LOGIN, "user|anything"));
    }

    @Test
    void successfulLoginMigratesLegacyHashExactlyOnce() throws Exception {
        User user = addUser("");
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest("legacy123".getBytes(StandardCharsets.UTF_8));
        String legacy = Base64.getEncoder().encodeToString(digest);
        user.setPassWord(legacy);

        assertEquals(ERROR, request(session1, LOGIN, "user|wrong"));
        assertEquals(legacy, user.getPassWord());
        assertEquals(0, saves.get());

        assertEquals(SUCCESS, request(session1, LOGIN, "user|legacy123"));
        String upgraded = user.getPassWord();
        assertTrue(upgraded.startsWith("$2a$"));
        assertEquals(1, saves.get());

        assertEquals(SUCCESS, request(session2, LOGIN, "user|legacy123"));
        assertEquals(ERROR, request(session2, LOGIN, "user|wrong"));
        assertEquals(upgraded, user.getPassWord());
        assertEquals(1, saves.get());
    }

    @Test
    void passwordChangeRequiresCurrentPasswordAndRevokesOtherSessions() {
        User user = addUser("oldpass123");
        String original = user.getPassWord();
        assertEquals(SUCCESS, request(session1, LOGIN, "user|oldpass123"));
        assertEquals(SUCCESS, request(session2, LOGIN, "user|oldpass123"));

        for (Object update : List.of(
                new ProfileUpdatePayload("user", "", null, "newpass123"),
                new ProfileUpdatePayload("user", "", "", "newpass123"),
                new ProfileUpdatePayload("user", "", "wrong", "newpass123"),
                "user||newpass123",
                new ProfileUpdatePayload("user", "", "oldpass123", "12345"))) {
            assertEquals(ERROR, request(session1, UPDATE_PROFILE, update));
            assertEquals(original, user.getPassWord());
            assertEquals(0, saves.get());
        }
        assertEquals(SUCCESS, request(session2, GET_AUCTION_LIST, null));

        var change = new ProfileUpdatePayload("user", "", "oldpass123", "new|pass123");
        assertEquals(SUCCESS, request(session1, UPDATE_PROFILE, change));
        assertEquals(1, saves.get());
        assertEquals(SUCCESS, request(session1, GET_AUCTION_LIST, null));
        assertEquals(ERROR, request(session2, GET_AUCTION_LIST, null));
        assertEquals(ERROR, request(session2, LOGIN, "user|oldpass123"));
        assertEquals(ERROR, request(session2, LOGIN, "user|new"));
        assertEquals(SUCCESS, request(session2, LOGIN, "user|new|pass123"));
    }

    @Test
    void emailUpdateRejectsInvalidAddressesAndEmptyChanges() {
        User user = addUser("oldpass123");
        assertEquals(SUCCESS, request(session1, LOGIN, "user|oldpass123"));
        for (String email : List.of("@", "no-domain", "a|b@test.com", "")) {
            var update = new ProfileUpdatePayload("user", email, "", "");
            assertEquals(ERROR, request(session1, UPDATE_PROFILE, update), email);
            assertEquals(EMAIL, user.getEmail());
            assertEquals(0, saves.get());
        }
        var update = new ProfileUpdatePayload("user", "new@example.com", "", "");
        assertEquals(SUCCESS, request(session1, UPDATE_PROFILE, update));
        assertEquals("new@example.com", user.getEmail());
        assertEquals(1, saves.get());
    }

    @Test
    void invalidRegistrationsNeverCreateAccounts() {
        for (Object payload : new Object[] {
                "|password|user@example.com", "   |password|user@example.com",
                "ab|password|user@example.com", "bad user|password|user@example.com",
                "user|123|user@example.com", "user|password|@gmail.com",
                "user|password|invalid", null, 123}) {
            assertEquals(ERROR, request(session1, REGISTER, payload), String.valueOf(payload));
            assertEquals(existingUsers, usernames());
            assertEquals(0, saves.get());
        }
    }

    @Test
    void registrationPersistsBcryptPassword() {
        assertEquals(SUCCESS, request(session1, REGISTER, "user|password|user@example.com"));
        User user = users.getUser("user");
        assertNotNull(user);
        assertTrue(user.getPassWord().startsWith("$2a$"));
        assertTrue(user.verifyPassword("password"));
        assertEquals(1, saves.get());
    }

    @Test
    void malformedLoginReturnsAnErrorMessage() {
        for (Object payload : new Object[] {null, 123, "onlyuser", "user|"}) {
            Response response = session1.processRequest(new Request(LOGIN, payload));
            assertEquals(ERROR, response.getStatus(), String.valueOf(payload));
            assertNotNull(response.getMessage());
            assertFalse(response.getMessage().isBlank());
        }
    }
}
