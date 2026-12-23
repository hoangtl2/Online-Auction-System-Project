package com.auction.utils;

import com.auction.client.NetworkClient;
import com.auction.model.User;
import com.auction.notification.NotificationService;
import com.auction.protocol.Response;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.image.Image;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.stage.Stage;

import java.io.File;
import java.io.IOException;

import javafx.animation.FadeTransition;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

public class UIUtils {

    public static Image loadLocalImage(String path, double width, double height) {
        if (path == null || path.isBlank()) return null;
        try {
            File file = new File(path);
            if (!file.isFile()) return null;
            Image img = new Image(file.toURI().toString(), width, height, true, true);
            return img.isError() ? null : img;
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean handleForceLogout(Response response, User currentUser, Node anchor, Runnable cleanup) {
        if (response == null || response.getMessage() == null
                || !response.getMessage().startsWith("FORCE_LOGOUT|")) return false;

        String[] parts = response.getMessage().split("\\|", 2);
        if (parts.length == 2 && currentUser != null && parts[1].equals(currentUser.getUserName())) {
            if (cleanup != null) cleanup.run();
            NetworkClient.getInstance().removeAllListeners();
            AppContext.logout();

            if (anchor != null && anchor.getScene() != null && anchor.getScene().getWindow() instanceof Stage stage) {
                double _w = stage.getWidth(), _h = stage.getHeight();
                double _x = stage.getX(), _y = stage.getY();
                try {
                    Parent root = FXMLLoader.load(UIUtils.class.getResource("/com/auction/view/Login.fxml"));
                    stage.setScene(new Scene(root));
                    stage.setWidth(_w);
                    stage.setHeight(_h);
                    stage.setX(_x);
                    stage.setY(_y);
                } catch (IOException ex) {
                    ex.printStackTrace();
                }
                Alert alert = new Alert(Alert.AlertType.WARNING);
                alert.setTitle("Tài khoản bị khóa");
                alert.setHeaderText(null);
                alert.setContentText("Tài khoản của bạn đã bị Admin khóa.\nBạn đã được đăng xuất tự động.");
                alert.show();
            }
        }
        return true;
    }

    public static boolean handleConnectionEvent(Response response, Node anchor, Runnable onRestored) {
        String msg = response != null ? response.getMessage() : null;
        if ("CONNECTION_LOST".equals(msg)) {
            if (anchor != null && anchor.getScene() != null) {
                NotificationService.get().warning("⚠️ Mất kết nối tới server. Đang thử kết nối lại...", anchor);
            }
            return true;
        }
        if ("CONNECTION_RESTORED".equals(msg)) {
            if (onRestored != null) onRestored.run();
            if (anchor != null && anchor.getScene() != null) {
                NotificationService.get().success("✅ Đã kết nối lại với server.", anchor);
            }
            return true;
        }
        if ("CONNECTION_FAILED".equals(msg)) {
            Alert alert = new Alert(Alert.AlertType.ERROR);
            alert.setTitle("❌ Mất kết nối");
            alert.setHeaderText(null);
            alert.setContentText(response.getData() != null ? response.getData().toString()
                    : "Không thể kết nối tới server. Vui lòng khởi động lại ứng dụng.");
            alert.show();
            return true;
        }
        return false;
    }

    public static void applyFadeIn(Node node) {
        FadeTransition ft = new FadeTransition(Duration.millis(500), node);
        ft.setFromValue(0.0);
        ft.setToValue(1.0);
        ft.play();
    }

    public static void showLoadingSpinner(StackPane root, Runnable actionAfterDelay) {
        // Create an overlay rectangle
        Rectangle overlay = new Rectangle(root.getWidth(), root.getHeight(), Color.rgb(0, 0, 0, 0.4));
        overlay.widthProperty().bind(root.widthProperty());
        overlay.heightProperty().bind(root.heightProperty());
        
        ProgressIndicator spinner = new ProgressIndicator();
        spinner.setStyle("-fx-progress-color: white;");
        spinner.setMaxSize(50, 50);
        
        VBox loadingBox = new VBox(spinner);
        loadingBox.setAlignment(Pos.CENTER);
        
        StackPane overlayPane = new StackPane(overlay, loadingBox);
        root.getChildren().add(overlayPane);
        
        // Fade in overlay
        FadeTransition fadeIn = new FadeTransition(Duration.millis(200), overlayPane);
        fadeIn.setFromValue(0);
        fadeIn.setToValue(1);
        fadeIn.play();

        // Simulate server response delay
        Task<Void> task = new Task<Void>() {
            @Override
            protected Void call() throws Exception {
                Thread.sleep(1500); // Simulate 1.5s delay
                return null;
            }
        };
        
        task.setOnSucceeded(e -> {
            FadeTransition fadeOut = new FadeTransition(Duration.millis(200), overlayPane);
            fadeOut.setFromValue(1);
            fadeOut.setToValue(0);
            fadeOut.setOnFinished(ev -> {
                root.getChildren().remove(overlayPane);
                if (actionAfterDelay != null) {
                    actionAfterDelay.run();
                }
            });
            fadeOut.play();
        });
        
        new Thread(task).start();
    }
}
