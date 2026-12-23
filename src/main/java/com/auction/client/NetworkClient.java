package com.auction.client;

import com.auction.model.Auction;
import com.auction.protocol.AccountProfile;
import com.auction.protocol.AccountSummary;
import com.auction.protocol.AuctionView;
import com.auction.protocol.ActionType;
import java.util.List;
import com.auction.protocol.Request;
import com.auction.protocol.Response;
import com.auction.protocol.SerializationFilter;
import com.auction.protocol.StatusType;
import javafx.application.Platform;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Singleton TCP client với nhiều listener và tự động kết nối lại. */
public class NetworkClient {

    private static volatile NetworkClient instance;

    private final Object ioLock = new Object();
    private volatile Socket socket;
    private volatile ObjectOutputStream out;
    private volatile ObjectInputStream in;
    private final ExecutorService sendExecutor = Executors.newSingleThreadExecutor(
            task -> daemonThread("auction-send", task));

    // Dùng Map thay vì 1 listener — mỗi màn hình giữ key riêng
    private final Map<String, Consumer<Response>> listeners = new ConcurrentHashMap<>();

    // Key mặc định cho backward compatibility
    private static final String DEFAULT_KEY = "default";

    private volatile int maxRetry = 3;
    private volatile long retryDelayMs = 2000L;
    private volatile Consumer<Runnable> uiDispatcher = Platform::runLater;
    private volatile Runnable onSessionLost;

    // ioLock guards connection transitions. Invalidate queued work on explicit changes.
    private volatile long generation;
    private String savedAddress;
    private int savedPort;
    private boolean isReconnecting;

    NetworkClient() {}

    private static Thread daemonThread(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    void setUiDispatcher(Consumer<Runnable> dispatcher) {
        uiDispatcher = dispatcher;
    }

    private void dispatchUi(Runnable task) {
        long current = generation;
        uiDispatcher.accept(() -> {
            if (generation == current) task.run();
        });
    }

    void setReconnectConfig(int maxRetry, long retryDelayMs) {
        if (maxRetry < 0 || retryDelayMs < 0) throw new IllegalArgumentException();
        this.maxRetry = maxRetry;
        this.retryDelayMs = retryDelayMs;
    }

    public void setOnSessionLost(Runnable callback) {
        onSessionLost = callback;
    }

    public static NetworkClient getInstance() {
        if (instance == null) {
            synchronized (NetworkClient.class) {
                if (instance == null) {
                    instance = new NetworkClient();
                }
            }
        }
        return instance;
    }

    // ─── EventBus API ────────────────────────────────────────────────────────

    /**
     * Đăng ký listener với key định danh (VD: "seller", "admin", "bidder").
     * Mỗi key ghi đè listener cũ có cùng key — nhưng không ảnh hưởng key khác.
     */
    public void addEventListener(String key, Consumer<Response> callback) {
        listeners.put(key, callback);
    }

    /** Gỡ listener theo key khi màn hình đóng/navigate đi. */
    public void removeEventListener(String key) {
        listeners.remove(key);
    }

    /** Backward compatibility: setOnResponseReceived → ghi vào key "default". */
    public void setOnResponseReceived(Consumer<Response> callback) {
        listeners.put(DEFAULT_KEY, callback);
    }

    /** Backward compatibility: removeOnResponseReceived → xóa key "default". */
    public void removeOnResponseReceived() {
        listeners.remove(DEFAULT_KEY);
    }

    /** Xóa toàn bộ listeners (khi disconnect hoàn toàn). */
    public void removeAllListeners() {
        listeners.clear();
    }

    // ─── Network API ─────────────────────────────────────────────────────────

    private long saveEndpoint(String serverAddress, int port) {
        synchronized (ioLock) {
            savedAddress = serverAddress;
            savedPort = port;
            // Prevent sends from starting a second attempt during the handshake.
            isReconnecting = true;
            return ++generation;
        }
    }

    public void connect(String serverAddress, int port) {
        long current = saveEndpoint(serverAddress, port);
        if (!doConnect(serverAddress, port, current)) {
            synchronized (ioLock) {
                if (current == generation) isReconnecting = false;
            }
        }
    }

    public void connectAsync(String serverAddress, int port) {
        long current = saveEndpoint(serverAddress, port);
        daemonThread("auction-connect", () -> {
            if (doConnect(serverAddress, port, current)) return;
            synchronized (ioLock) {
                if (current != generation) return;
                isReconnecting = false;
                attemptReconnect();
            }
        }).start();
    }

    private static void closeQuietly(Socket socket, ObjectOutputStream out, ObjectInputStream in) {
        try { if (in != null) in.close(); } catch (IOException ignored) {}
        try { if (out != null) out.close(); } catch (IOException ignored) {}
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
    }

    private void closeConnectionQuietly() {
        synchronized (ioLock) {
            closeQuietly(socket, out, in);
            in = null;
            out = null;
            socket = null;
        }
    }

    private boolean doConnect(String serverAddress, int port, long expectedGeneration) {
        synchronized (ioLock) {
            if (expectedGeneration != generation) return false;
            closeConnectionQuietly();
        }

        Socket s = new Socket();
        ObjectOutputStream newOut = null;
        ObjectInputStream newIn = null;
        try {
            s.connect(new InetSocketAddress(serverAddress, port), 5000);
            // Bound the stream header handshake, then allow idle connections.
            s.setSoTimeout(5000);
            newOut = new ObjectOutputStream(s.getOutputStream());
            newOut.flush();
            newIn = new ObjectInputStream(s.getInputStream());
            SerializationFilter.apply(newIn);
            s.setSoTimeout(0);
        } catch (IOException e) {
            closeQuietly(s, newOut, newIn);
            return false;
        }

        synchronized (ioLock) {
            if (expectedGeneration != generation || savedAddress == null) {
                closeQuietly(s, newOut, newIn);
                return false;
            }
            this.socket = s;
            this.out = newOut;
            this.in = newIn;
            this.isReconnecting = false;
            startListening(s, newIn);
            return true;
        }
    }

    public boolean isConnected() {
        synchronized (ioLock) {
            return socket != null && !socket.isClosed() && socket.isConnected()
                    && out != null && in != null;
        }
    }

    public void sendRequest(Request request) {
        long current = generation;
        sendExecutor.execute(() -> {
            synchronized (ioLock) {
                if (current != generation) return;
                if (!isConnected()) {
                    if (savedAddress != null && !isReconnecting) {
                        attemptReconnect();
                    } else {
                        broadcastConnectionEvent(StatusType.ERROR, "CONNECTION_LOST",
                                "Chưa kết nối tới server.");
                    }
                    return;
                }
                try {
                    out.reset();
                    out.writeObject(request);
                    out.flush();
                } catch (IOException e) {
                    closeConnectionQuietly();
                    if (savedAddress != null) attemptReconnect();
                }
            }
        });
    }

    // ─── Convenience Methods ─────────────────────────────────────────────────

    public void login(String username, String password) {
        sendRequest(new Request(ActionType.LOGIN, username + "|" + password));
    }

    public void register(String username, String password, String email, String role) {
        sendRequest(new Request(ActionType.REGISTER,
                username + "|" + password + "|" + email + "|" + role));
    }

    public void register(String username, String password, String email, String role, String adminCode) {
        sendRequest(new Request(ActionType.REGISTER,
                username + "|" + password + "|" + email + "|" + role + "|" + adminCode));
    }

    public void approveAuction(String auctionId) {
        sendRequest(new Request(ActionType.APPROVE_AUCTION, auctionId));
    }

    public void rejectAuction(String auctionId) {
        sendRequest(new Request(ActionType.REJECT_AUCTION, auctionId));
    }

    public void cancelAuction(String auctionId) {
        sendRequest(new Request(ActionType.CANCEL_AUCTION, auctionId));
    }

    // ─── Listen Thread ───────────────────────────────────────────────────────

    static Response forDisplay(Response response) {
        Object data = response.getData();
        if (data instanceof AccountProfile profile) {
            data = profile.toUser();
        } else if (data instanceof List<?> rows && !rows.isEmpty()) {
            if (rows.get(0) instanceof AuctionView) {
                data = rows.stream().map(AuctionView.class::cast).map(Auction::fromView).toList();
            } else if (rows.get(0) instanceof AccountSummary) {
                data = rows.stream().map(AccountSummary.class::cast).map(AccountSummary::toUser).toList();
            }
        }
        return new Response(response.getStatus(), response.getMessage(), data);
    }

    private void startListening(Socket activeSocket, ObjectInputStream activeIn) {
        daemonThread("auction-listen", () -> {
            try {
                while (activeSocket == socket && !activeSocket.isClosed()) {
                    Response response = forDisplay((Response) activeIn.readObject());
                    if (Response.LOGGED_OUT.equals(response.getMessage())) continue;
                    synchronized (ioLock) {
                        if (socket != activeSocket) break;
                        broadcast(response);
                    }
                }
            } catch (Exception e) {
                if (!activeSocket.isClosed()) {
                    System.err.println("Mất kết nối tới Server: " + e.getMessage());
                }
            } finally {
                synchronized (ioLock) {
                    if (socket == activeSocket) {
                        closeConnectionQuietly();
                        if (savedAddress != null) attemptReconnect();
                    }
                }
            }
        }).start();
    }

    private void attemptReconnect() {
        synchronized (ioLock) {
            if (savedAddress == null || isReconnecting || isConnected()) return;
            isReconnecting = true;
            long current = generation;
            Runnable callback = onSessionLost;
            if (callback != null) dispatchUi(callback);
            if (current != generation) return;
            broadcastConnectionEvent(StatusType.ERROR, "CONNECTION_LOST",
                    "⚠️ Mất kết nối tới server. Đang thử kết nối lại...");
            daemonThread("auction-reconnect", () -> retryConnection(current)).start();
        }
    }

    private void retryConnection(long current) {
        for (int attempt = 0; attempt < maxRetry; attempt++) {
            try {
                Thread.sleep(retryDelayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                synchronized (ioLock) {
                    if (current == generation) isReconnecting = false;
                }
                return;
            }
            String address;
            int port;
            synchronized (ioLock) {
                if (current != generation || savedAddress == null || !isReconnecting) return;
                address = savedAddress;
                port = savedPort;
            }
            boolean connected = doConnect(address, port, current);
            synchronized (ioLock) {
                if (current != generation || savedAddress == null) return;
                if (connected) {
                    if (!isConnected()) return;
                    broadcastConnectionEvent(StatusType.SUCCESS, "CONNECTION_RESTORED",
                            "✅ Đã kết nối lại với server thành công!");
                    return;
                }
            }
        }
        synchronized (ioLock) {
            if (current != generation || savedAddress == null || !isReconnecting) return;
            isReconnecting = false;
            broadcastConnectionEvent(StatusType.ERROR, "CONNECTION_FAILED",
                    "❌ Không thể kết nối lại sau " + maxRetry
                            + " lần thử. Vui lòng khởi động lại ứng dụng.");
        }
    }

    private void broadcastConnectionEvent(StatusType status, String eventType, String message) {
        broadcast(new Response(status, eventType, message));
    }

    private void broadcast(Response response) {
        dispatchUi(() -> {
            for (Consumer<Response> listener : listeners.values()) {
                try {
                    listener.accept(response);
                } catch (Exception ex) {
                    System.err.println("⚠️ Lỗi trong listener: " + ex.getMessage());
                }
            }
        });
    }

    public void disconnect() {
        synchronized (ioLock) {
            savedAddress = null;
            isReconnecting = false;
            generation++;
            listeners.clear();
            closeConnectionQuietly();
        }
    }
}
