package com.auction.server;

import com.auction.dao.impl.UserDAOImpl;
import com.auction.exception.InsufficientBalanceException;
import com.auction.model.*;
import com.auction.protocol.*;
import com.auction.utils.UserManager;
import org.junit.jupiter.api.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static com.auction.protocol.ActionType.DEPOSIT;
import static com.auction.protocol.ActionType.WITHDRAW;
import static org.junit.jupiter.api.Assertions.*;

class ClientHandlerWalletTest {
    private final UserManager users = UserManager.getInstance();
    private final Bidder bidder = new Bidder("wallet-bidder", "pass", "bidder@example.test", 100);
    private final Seller seller = new Seller("wallet-seller", "pass", "seller@example.test");
    private final Admin admin = new Admin("wallet-admin", "pass", "admin@example.test", "ADMIN");

    @BeforeEach
    void setUp() {
        ServerApp.setUserDAO(new UserDAOImpl() {
            @Override
            public boolean saveDataToFile() {
                return true;
            }
        });
        seller.setBalance(100);
        users.addUser(bidder);
        users.addUser(seller);
        users.addUser(admin);
    }

    @AfterEach
    void tearDown() {
        ServerApp.setUserDAO(null);
        users.removeUser(bidder.getUserName());
        users.removeUser(seller.getUserName());
        users.removeUser(admin.getUserName());
    }

    private ClientHandler login(User user) {
        ClientHandler client = new ClientHandler(null);
        Response response = client.processRequest(new Request(ActionType.LOGIN, user.getUserName() + "|pass"));
        assertEquals(StatusType.SUCCESS, response.getStatus());
        return client;
    }

    private WalletTransaction transact(ClientHandler client, User user, ActionType action, double expectedBalance) {
        Response response = client.processRequest(new Request(action, user.getUserName() + "|25.50"));
        assertEquals(StatusType.SUCCESS, response.getStatus());
        WalletTransaction tx = assertInstanceOf(WalletTransaction.class, response.getData());
        assertEquals(action == DEPOSIT ? WalletTransaction.Type.DEPOSIT : WalletTransaction.Type.WITHDRAW,
                tx.getType());
        assertEquals(25.5, tx.getAmount());
        assertEquals(expectedBalance, tx.getBalanceAfter());
        return tx;
    }

    @Test
    void bidderRecordsDepositAndWithdrawal() {
        ClientHandler client = login(bidder);
        WalletTransaction deposit = transact(client, bidder, DEPOSIT, 125.5);
        assertEquals(125.5, bidder.getBalance());
        assertEquals(List.of(deposit), bidder.getWalletHistory());
        WalletTransaction withdrawal = transact(client, bidder, WITHDRAW, 100);
        assertEquals(100, bidder.getBalance());
        assertEquals(List.of(withdrawal, deposit), bidder.getWalletHistory());
    }

    @Test
    void sellerRecordsDepositAndWithdrawal() {
        ClientHandler client = login(seller);
        WalletTransaction deposit = transact(client, seller, DEPOSIT, 125.5);
        assertEquals(125.5, seller.getBalance());
        assertEquals(List.of(deposit), seller.getWalletHistory());
        WalletTransaction withdrawal = transact(client, seller, WITHDRAW, 100);
        assertEquals(100, seller.getBalance());
        assertEquals(List.of(withdrawal, deposit), seller.getWalletHistory());
    }

    private void assertRejected(ClientHandler client, ActionType action, Object payload) {
        double bidderBalance = bidder.getBalance();
        double sellerBalance = seller.getBalance();
        var bidderHistory = List.copyOf(bidder.getWalletHistory());
        var sellerHistory = List.copyOf(seller.getWalletHistory());
        String context = action + " " + payload;
        assertEquals(StatusType.ERROR, client.processRequest(new Request(action, payload)).getStatus(), context);
        assertEquals(bidderBalance, bidder.getBalance(), context);
        assertEquals(sellerBalance, seller.getBalance(), context);
        assertEquals(bidderHistory, bidder.getWalletHistory(), context);
        assertEquals(sellerHistory, seller.getWalletHistory(), context);
    }

    @Test
    void invalidAmountsAndMalformedRequestsPreserveExistingWallets() {
        for (User user : List.of(bidder, seller)) {
            ClientHandler client = login(user);
            transact(client, user, DEPOSIT, 125.5);
            for (ActionType action : List.of(DEPOSIT, WITHDRAW)) {
                for (String amount : List.of("-1000", "0", "0.001", "NaN", "Infinity", "-Infinity",
                        "1e309", "abc", "", "10|20")) {
                    assertRejected(client, action, user.getUserName() + "|" + amount);
                }
                assertRejected(client, action, "");
                assertRejected(client, action, null);
                assertRejected(client, action, 123);
            }
        }
    }

    @Test
    void overdraftLeavesWalletUnchanged() {
        for (User user : List.of(bidder, seller)) {
            assertRejected(login(user), WITHDRAW, user.getUserName() + "|100.01");
        }
    }

    @Test
    void adminCannotUseWalletAndBidderCannotAccessSellerWallet() {
        ClientHandler adminClient = login(admin);
        ClientHandler bidderClient = login(bidder);
        for (ActionType action : List.of(DEPOSIT, WITHDRAW)) {
            assertRejected(adminClient, action, admin.getUserName() + "|10");
            assertRejected(adminClient, action, bidder.getUserName() + "|10");
            assertRejected(bidderClient, action, seller.getUserName() + "|10");
        }
    }

    private static <T> List<T> race(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return task.call();
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void concurrentWalletRequestsConserveFunds() throws Exception {
        double initial = bidder.getBalance();
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            ClientHandler client = login(bidder);
            ActionType action = i % 2 == 0 ? DEPOSIT : WITHDRAW;
            String payload = bidder.getUserName() + (action == DEPOSIT ? "|5" : "|10");
            tasks.add(() -> {
                int successes = 0;
                for (int j = 0; j < 50; j++) {
                    Response response = client.processRequest(new Request(action, payload));
                    if (response.getStatus() == StatusType.SUCCESS) {
                        successes++;
                    } else {
                        assertEquals(WITHDRAW, action);
                        assertEquals(StatusType.ERROR, response.getStatus());
                    }
                    assertTrue(bidder.getBalance() >= 0);
                }
                return successes;
            });
        }
        List<Integer> counts = race(tasks);
        int deposits = 0;
        int withdrawals = 0;
        for (int i = 0; i < counts.size(); i += 2) {
            deposits += counts.get(i);
            withdrawals += counts.get(i + 1);
        }
        assertEquals(500, deposits);
        assertTrue(withdrawals > 0);
        assertTrue(bidder.getBalance() >= 0);
        assertEquals(initial + deposits * 5 - withdrawals * 10, bidder.getBalance(), 0.001);
        assertEquals(deposits + withdrawals, bidder.getWalletHistory().size());
    }

    @RepeatedTest(50)
    void bidAndWithdrawalCannotSpendTheSameFunds() throws Exception {
        ClientHandler client = login(bidder);
        LocalDateTime now = LocalDateTime.now();
        Auction auction = new Auction(new Art("Print", "Signed", 50, "Artist", 2020),
                seller, now.minusMinutes(1), now.plusHours(1));
        auction.setStatus(AuctionStatus.RUNNING);
        Callable<Boolean> bid = () -> {
            try {
                auction.processBid(new BidTransaction(auction, bidder, 100.0));
                return true;
            } catch (InsufficientBalanceException expected) {
                return false;
            }
        };
        Callable<Boolean> withdraw = () -> client.processRequest(
                new Request(WITHDRAW, bidder.getUserName() + "|100")).getStatus() == StatusType.SUCCESS;

        List<Boolean> results = race(List.of(bid, withdraw));
        boolean bidSucceeded = results.get(0);
        boolean withdrawSucceeded = results.get(1);
        assertNotEquals(bidSucceeded, withdrawSucceeded, "Exactly one operation should succeed");
        assertTrue(bidder.getBalance() >= 0);
        assertEquals(100.0, (bidSucceeded ? 100.0 : 0.0) + (withdrawSucceeded ? 100.0 : 0.0)
                + bidder.getBalance(), 0.001);
    }
}
