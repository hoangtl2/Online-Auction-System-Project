package com.auction.controller;

import com.auction.client.NetworkClient;
import com.auction.model.Admin;
import com.auction.model.User;
import com.auction.notification.FormValidator;
import com.auction.notification.NotificationService;
import com.auction.notification.NotificationType;
import com.auction.protocol.StatusType;
import com.auction.utils.AppContext;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.event.ActionEvent;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.stage.Stage;
import javafx.scene.Node;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import java.io.IOException;

public class LoginController {

    @FXML private StackPane rootPane;
    @FXML private TextField txtUsername;
    @FXML private PasswordField txtPassword;
    @FXML private TextField txtPasswordVisible;   // TextField hiện mật khẩu
    @FXML private Button btnTogglePassword;       // Nút mắt
    @FXML private Button btnLogin;
    @FXML private Button btnRegister;
    @FXML private Label  lblUsernameError;        // Lỗi inline dưới ô username
    @FXML private Label  lblPasswordError;        // Lỗi inline dưới ô password
    @FXML private HBox   hboxUsername;            // Border đỏ khi username lỗi
    @FXML private HBox   hboxPassword;            // Border đỏ khi password lỗi

    private boolean passwordVisible = false;

    // Realtime form validators
    private FormValidator usernameValidator;
    private FormValidator passwordValidator;

    @FXML
    public void initialize() {
        // Realtime validation — chỉ hiện lỗi sau khi user chạm vào field
        if (txtUsername != null && lblUsernameError != null) {
            usernameValidator = FormValidator.of(txtUsername)
                    .required("Vui lòng nhập tên đăng nhập")
                    .minLength(3, "Tên đăng nhập tối thiểu 3 ký tự")
                    .withErrorLabel(lblUsernameError)
                    .attach();
        }
        if (txtPassword != null && lblPasswordError != null) {
            passwordValidator = FormValidator.of(txtPassword)
                    .required("Vui lòng nhập mật khẩu")
                    .minLength(1, "Vui lòng nhập mật khẩu")
                    .withErrorLabel(lblPasswordError)
                    .attach();
        }
    }

    /** Toggle hiển thị / ẩn mật khẩu */
    @FXML
    public void onTogglePasswordVisibility(ActionEvent event) {
        passwordVisible = !passwordVisible;
        if (passwordVisible) {
            txtPasswordVisible.setText(txtPassword.getText());
            txtPasswordVisible.setVisible(true);
            txtPasswordVisible.setManaged(true);
            txtPassword.setVisible(false);
            txtPassword.setManaged(false);
            btnTogglePassword.setText("👁");   // mắt mở = đang hiện
        } else {
            txtPassword.setText(txtPasswordVisible.getText());
            txtPassword.setVisible(true);
            txtPassword.setManaged(true);
            txtPasswordVisible.setVisible(false);
            txtPasswordVisible.setManaged(false);
            btnTogglePassword.setText("🔒");  // khoá = đang ẩn
        }
    }

    /** Xoá toàn bộ lỗi inline */
    private void clearErrors() {
        setFieldError(lblUsernameError, hboxUsername, null);
        setFieldError(lblPasswordError, hboxPassword, null);
    }

    /** Hiện / ẩn lỗi inline dưới một field.
     *  msg == null → xoá lỗi; msg != null → hiện lỗi đỏ. */
    private void setFieldError(Label lbl, HBox box, String msg) {
        if (lbl != null) {
            if (msg != null) {
                lbl.setText("⚠ " + msg);
                lbl.setVisible(true);
                lbl.setManaged(true);
            } else {
                lbl.setText("");
                lbl.setVisible(false);
                lbl.setManaged(false);
            }
        }
        if (box != null) {
            if (msg != null) {
                box.setStyle(box.getStyle()
                        .replace("-fx-border-color: #333333", "")
                        .replace("-fx-border-color:#333333", "")
                        + "; -fx-border-color: #e74c3c;");
            } else {
                String s = box.getStyle()
                        .replaceAll(";?\\s*-fx-border-color:\\s*#e74c3c", "")
                        .trim();
                box.setStyle(s + "; -fx-border-color: #333333;");
            }
        }
    }

    /** Lấy mật khẩu từ field đang hiển thị */
    private String getCurrentPassword() {
        return passwordVisible ? txtPasswordVisible.getText() : txtPassword.getText();
    }

    @FXML
    public void onLoginClick(ActionEvent event) {
        if (btnLogin.isDisabled()) return;
        String username = txtUsername.getText().trim();
        String password = getCurrentPassword();

        clearErrors();

        // Validate client-side trước khi gửi request
        boolean usernameOk = (usernameValidator != null) ? usernameValidator.validate()
                : !username.isEmpty();
        boolean passwordOk = password.length() >= 1;

        if (!usernameOk) {
            if (username.isEmpty())
                setFieldError(lblUsernameError, hboxUsername, "Vui lòng nhập tên đăng nhập");
            return;
        }
        if (!passwordOk) {
            setFieldError(lblPasswordError, hboxPassword, "Vui lòng nhập mật khẩu");
            return;
        }

        if (!NetworkClient.getInstance().isConnected()) {
            NotificationService.get().error(ControllerResponses.CONNECTION_ERROR, rootPane);
            return;
        }
        btnLogin.setDisable(true);
        NetworkClient.getInstance().addEventListener("login", response -> {
            Platform.runLater(() -> {
                if (!btnLogin.isDisable() || !ControllerResponses.isAuthReply(response, User.class)) return;
                NetworkClient.getInstance().removeEventListener("login");
                btnLogin.setDisable(false);
                String msg = response.getMessage();
                if (ControllerResponses.connectionFailed(msg)) {
                    NotificationService.get().error(ControllerResponses.CONNECTION_ERROR, rootPane);
                    return;
                }
                if (response.getStatus() == StatusType.SUCCESS) {
                    try {
                        User userFromServer = (User) response.getData();
                        AppContext.setCurrentUser(userFromServer);
                        NotificationService.get().success("Đăng nhập thành công! Chào " + userFromServer.getUserName(), rootPane);
                        navigateToDashboard(event, userFromServer);
                    } catch (Exception e) {
                        NotificationService.get().error("Lỗi nạp giao diện: " + e.getMessage(), rootPane);
                    }
                } else {
                    clearErrors();
                    if (msg == null || msg.isBlank()) msg = "Đăng nhập thất bại.";
                    if (msg.toLowerCase().contains("sai mật khẩu")) {
                        setFieldError(lblPasswordError, hboxPassword, msg);
                    } else if (msg.toLowerCase().contains("khóa") || msg.toLowerCase().contains("không tồn tại")) {
                        setFieldError(lblUsernameError, hboxUsername, msg);
                    }
                    NotificationService.get().error(msg, rootPane);
                }
            });
        });
        NetworkClient.getInstance().login(username, password);
    }

    private void navigateToDashboard(ActionEvent event, User user) throws IOException {
        String fxmlPath;
        if (user instanceof Admin) {
            fxmlPath = "/com/auction/view/AdminDashboard.fxml";
        } else if (user instanceof com.auction.model.Seller) {
            fxmlPath = "/com/auction/view/SellerDashboard.fxml";
        } else {
            fxmlPath = "/com/auction/view/BidderDashboard.fxml";
        }

        FXMLLoader loader = new FXMLLoader(getClass().getResource(fxmlPath));
        Parent root = loader.load();
        Stage stage = (Stage) ((Node) event.getSource()).getScene().getWindow();
        double _w = stage.getWidth();
        double _h = stage.getHeight();
        double _x = stage.getX();
        double _y = stage.getY();
        stage.setScene(new Scene(root));
        stage.setWidth(_w);
        stage.setHeight(_h);
        stage.setX(_x);
        stage.setY(_y);
    }

    @FXML
    private void onRegisterClick(ActionEvent event) {
        try {
            Parent root = FXMLLoader.load(getClass().getResource("/com/auction/view/Register.fxml"));
            Stage stage = (Stage) ((Node) event.getSource()).getScene().getWindow();
            double _w2 = stage.getWidth();
            double _h2 = stage.getHeight();
            double _x2 = stage.getX();
            double _y2 = stage.getY();
            stage.setScene(new Scene(root));
            stage.setWidth(_w2);
            stage.setHeight(_h2);
            stage.setX(_x2);
            stage.setY(_y2);
        } catch (IOException e) {
            NotificationService.get().error("Không thể mở trang đăng ký!", rootPane);
        }
    }

    /** Xử lý khi nhấn "Quên mật khẩu?" */
    @FXML
    private void onForgotPasswordClick(ActionEvent event) {
        // Thay thế Alert mặc định bằng dark theme alert
        NotificationService.get().alert(
                ((Node) event.getSource()).getScene().getWindow(),
                "Hướng dẫn khôi phục tài khoản",
                "Các bước đặt lại mật khẩu:\n\n" +
                        "1️⃣  Liên hệ Admin hệ thống BidPrecision\n" +
                        "2️⃣  Cung cấp tên đăng nhập và email đã đăng ký\n" +
                        "3️⃣  Admin sẽ reset và gửi mật khẩu mới cho bạn\n\n" +
                        "📧 admin@bidprecision.vn\n" +
                        "📞 Hotline: 1800-BIDPRECISION",
                NotificationType.INFO
        );
    }
}