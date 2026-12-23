package com.auction.client;

import com.auction.protocol.ActionType;
import com.auction.protocol.Request;
import com.auction.protocol.Response;
import com.auction.protocol.StatusType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class NetworkClientReconnectTest {
    private static final String HOST = "127.0.0.1";
    private static final int TIMEOUT_MS = 5000;

    private final NetworkClient client = new NetworkClient();
    private final BlockingQueue<Response> events = new LinkedBlockingQueue<>();
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private ServerSocket server;
    private Socket peer;

    @BeforeEach
    void configureClient() {
        client.setUiDispatcher(Runnable::run);
        client.setReconnectConfig(2, 50);
        client.addEventListener("test", events::add);
    }

    @AfterEach
    void tearDown() throws Exception {
        try (ServerSocket listener = server; Socket accepted = peer) {
            client.disconnect();
        } finally {
            workers.shutdownNow();
            // disconnect() allows reuse and leaves the private send worker alive.
            Field field = NetworkClient.class.getDeclaredField("sendExecutor");
            field.setAccessible(true);
            ExecutorService sender = (ExecutorService) field.get(client);
            sender.shutdownNow();
            assertTrue(workers.awaitTermination(10, SECONDS), "Test workers still running");
            assertTrue(sender.awaitTermination(5, SECONDS), "Send worker still running");
        }
    }

    private ObjectInputStream connect() throws Exception {
        server = new ServerSocket(0, 10, InetAddress.getByName(HOST));
        server.setSoTimeout(TIMEOUT_MS);
        int port = server.getLocalPort();
        // connect() blocks until the server writes its stream header.
        Future<?> connection = workers.submit(() -> client.connect(HOST, port));
        ObjectInputStream input = acceptPeer();
        connection.get(TIMEOUT_MS, MILLISECONDS);
        assertTrue(client.isConnected());
        return input;
    }

    private ObjectInputStream acceptPeer() throws IOException {
        peer = server.accept();
        peer.setSoTimeout(TIMEOUT_MS);
        new ObjectOutputStream(peer.getOutputStream()).flush();
        return new ObjectInputStream(peer.getInputStream());
    }

    private void assertNextEvent(String message, StatusType status) throws InterruptedException {
        Response event = events.poll(TIMEOUT_MS, MILLISECONDS);
        assertNotNull(event, "Timed out waiting for " + message);
        assertEquals(message, event.getMessage());
        assertEquals(status, event.getStatus());
    }

    @Test
    void deadSocketDisconnectMarksClientDisconnectedAndFailsWithoutFalseRestore() throws Exception {
        connect();
        // Refuse retries before the peer's EOF can trigger one.
        server.close();
        peer.close();

        assertNextEvent("CONNECTION_LOST", StatusType.ERROR);
        assertNextEvent("CONNECTION_FAILED", StatusType.ERROR);
        assertFalse(client.isConnected());
        assertNull(events.poll(200, MILLISECONDS), "Unexpected event after retry exhaustion");
    }

    @Test
    void reconnectRestoresConnectionWithSuccessStatusAndResumesTraffic() throws Exception {
        connect();
        peer.close();
        assertNextEvent("CONNECTION_LOST", StatusType.ERROR);

        ObjectInputStream input = acceptPeer();
        assertNextEvent("CONNECTION_RESTORED", StatusType.SUCCESS);
        assertTrue(client.isConnected());

        client.sendRequest(new Request(ActionType.APPROVE_AUCTION, "after-reconnect"));
        Request received = assertInstanceOf(Request.class, input.readObject());
        assertEquals(ActionType.APPROVE_AUCTION, received.getAction());
        assertEquals("after-reconnect", received.getPayload());
    }

    @Test
    void concurrentSendRequestsPreserveStreamIntegrity() throws Exception {
        ObjectInputStream input = connect();
        CyclicBarrier start = new CyclicBarrier(4);
        List<Future<?>> sends = new ArrayList<>();
        Set<String> expected = new HashSet<>();
        for (int worker = 0; worker < 4; worker++) {
            String prefix = "auction-" + worker + "-";
            for (int i = 0; i < 25; i++) {
                expected.add(prefix + i);
            }
            sends.add(workers.submit(() -> {
                start.await(TIMEOUT_MS, MILLISECONDS);
                for (int i = 0; i < 25; i++) {
                    client.sendRequest(new Request(ActionType.APPROVE_AUCTION, prefix + i));
                }
                return null;
            }));
        }
        for (Future<?> send : sends) {
            send.get(TIMEOUT_MS, MILLISECONDS);
        }

        Set<String> received = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            Request request = assertInstanceOf(Request.class, input.readObject());
            assertEquals(ActionType.APPROVE_AUCTION, request.getAction());
            String payload = assertInstanceOf(String.class, request.getPayload());
            assertTrue(received.add(payload), "Duplicate payload " + payload);
        }
        assertEquals(expected, received);
    }

    @Test
    void sendingWhileDisconnectedEmitsConnectionLost() throws InterruptedException {
        client.sendRequest(new Request(ActionType.GET_AUCTION_LIST, null));
        assertNextEvent("CONNECTION_LOST", StatusType.ERROR);
    }

    @Test
    void intentionalDisconnectSuppressesAutoReconnect() throws Exception {
        connect();
        client.disconnect();
        assertFalse(client.isConnected());

        // disconnect() clears listeners. Also check the server for silent retries.
        client.addEventListener("test", events::add);
        server.setSoTimeout(200);
        assertThrows(SocketTimeoutException.class, () -> {
            try (Socket unexpected = server.accept()) {
                fail("Unexpected reconnect from " + unexpected.getRemoteSocketAddress());
            }
        });
        assertNull(events.poll(), "Unexpected connection event after disconnect");
        assertFalse(client.isConnected());
    }
}
