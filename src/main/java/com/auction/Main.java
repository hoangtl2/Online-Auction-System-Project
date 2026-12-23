package com.auction;

import com.auction.client.NetworkClient;
import com.auction.utils.AppContext;
import java.io.IOException;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

public class Main extends Application {

    @Override
    public void start(Stage primaryStage) throws Exception {
        NetworkClient client = NetworkClient.getInstance();
        client.setOnSessionLost(() -> {
            if (AppContext.getCurrentUser() == null) return;
            AppContext.setCurrentUser(null);
            client.removeAllListeners();
            try {
                primaryStage.getScene().setRoot(FXMLLoader.load(getClass().getResource("/com/auction/view/Login.fxml")));
            } catch (IOException e) {
                throw new IllegalStateException("Không thể mở lại màn hình đăng nhập.", e);
            }
        });
        String host = setting("auction.server.host", "AUCTION_SERVER_HOST", "localhost");
        int port = parsePort(setting("auction.server.port", "AUCTION_SERVER_PORT", "8888"));
        client.connectAsync(host, port);

        Parent root = FXMLLoader.load(getClass().getResource("/com/auction/view/Login.fxml"));
        primaryStage.setTitle("Hệ thống Đấu giá Online 2026");
        primaryStage.setScene(new Scene(root));
        primaryStage.show();
    }

    private static String setting(String property, String environment, String fallback) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) value = System.getenv(environment);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static int parsePort(String value) {
        try {
            int port = Integer.parseInt(value);
            return port >= 1 && port <= 65535 ? port : 8888;
        } catch (NumberFormatException e) {
            return 8888;
        }
    }

    @Override
    public void stop() {
        // 2. Ngắt kết nối an toàn khi đóng app
        com.auction.client.NetworkClient.getInstance().disconnect();
    }

    // --- PHẦN BẠN BỊ THIẾU LÀ Ở ĐÂY ---
    public static void main(String[] args) {
        launch(args); // Lệnh này sẽ kích hoạt JavaFX và gọi hàm start() ở trên
    }
}