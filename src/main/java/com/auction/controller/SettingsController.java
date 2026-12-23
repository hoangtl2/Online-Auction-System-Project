package com.auction.controller;

import com.auction.client.NetworkClient;
import com.auction.model.Bidder;
import com.auction.model.Seller;
import com.auction.model.User;
import com.auction.protocol.ActionType;
import com.auction.protocol.ProfileUpdatePayload;
import com.auction.protocol.Request;
import com.auction.protocol.StatusType;
import com.auction.utils.AppContext;
import com.auction.utils.CurrencyFormatter;
import com.auction.utils.NotificationUtil;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

import java.io.IOException;

public class SettingsController {

    @FXML private StackPane rootPane;
    @FXML private Label lblUsername;
    @FXML private Label lblEmail;
    @FXML private Label lblRole;
    @FXML private Label lblBalance;
    @FXML private Label lblAvatarInitials; // Avatar initials circle
    @FXML private TextField txtUsernameDisplay;
    @FXML private TextField txtNewEmail;
    @FXML private PasswordField txtCurrentPassword;
    @FXML private PasswordField txtNewPassword;
    @FXML private PasswordField txtConfirmNewPassword;
    @FXML private ToggleButton toggleOutbid;
    @FXML private ToggleButton toggleAuctionEnd;
    @FXML private ToggleButton toggleNews;

    private static final String LISTENER_KEY = "settings";
    private User currentUser;

    @FXML
    public void initialize() {
        currentUser = AppContext.getCurrentUser();
        if (currentUser == null) return;

        String name = currentUser.getUserName();
        if (lblUsername    != null) lblUsername.setText(name);
        if (lblEmail       != null) lblEmail.setText(currentUser.getEmail());
        if (lblAvatarInitials != null)
            lblAvatarInitials.setText(name.substring(0, 1).toUpperCase());
        // Hiển thị tên đăng nhập ở ô read-only
        if (txtUsernameDisplay != null) txtUsernameDisplay.setText(name);
        // Áp dụng style toggle ban đầu
        applyToggleStyle(toggleOutbid);
        applyToggleStyle(toggleAuctionEnd);
        applyToggleStyle(toggleNews);

        if (lblRole != null) {
            String role = (currentUser instanceof com.auction.model.Admin) ? "Quản trị viên" :
                    (currentUser instanceof Seller) ? "Người bán" : "Người mua";
            lblRole.setText(role);
        }
        if (lblBalance != null) {
            if (currentUser instanceof Bidder bid) {
                lblBalance.setText(CurrencyFormatter.format(bid.getBalance()));
            } else if (currentUser instanceof Seller sel) {
                lblBalance.setText(CurrencyFormatter.format(sel.getBalance()));
            } else {
                lblBalance.setText("N/A (Admin)");
            }
        }

        // Dùng addEventListener (không ghi đè listener khác)
        NetworkClient.getInstance().addEventListener(LISTENER_KEY, response -> {
            Platform.runLater(() -> {
                String msg = response.getMessage();

                // FIX: Xử lý FORCE_LOGOUT — user bị admin khóa khi đang ở Settings
                if (msg != null && msg.startsWith("FORCE_LOGOUT|")) {
                    String logoutTarget = msg.split("\\|")[1];
                    if (currentUser != null && logoutTarget.equals(currentUser.getUserName())) {
                        NetworkClient.getInstance().removeEventListener(LISTENER_KEY);
                        AppContext.logout();
                        try {
                            Parent root = FXMLLoader.load(getClass().getResource("/com/auction/view/Login.fxml"));
                            Stage stage = (Stage) (rootPane.getScene() != null
                                    ? rootPane.getScene().getWindow() : null);
                            if (stage != null) {
                                double _w = stage.getWidth();
                                double _h = stage.getHeight();
                                double _x = stage.getX();
                                double _y = stage.getY();
                                stage.setScene(new Scene(root));
                                stage.setWidth(_w);
                                stage.setHeight(_h);
                                stage.setX(_x);
                                stage.setY(_y);
                                javafx.scene.control.Alert alert = new javafx.scene.control.Alert(
                                        javafx.scene.control.Alert.AlertType.WARNING);
                                alert.setTitle("⚠️ Tài khoản bị khóa");
                                alert.setHeaderText(null);
                                alert.setContentText("🚫 Tài khoản của bạn đã bị Admin khóa.\nBạn đã được đăng xuất tự động.");
                                alert.show();
                            }
                        } catch (java.io.IOException ex) { ex.printStackTrace(); }
                    }
                    return;
                }

                if (response.getStatus() == StatusType.SUCCESS) {
                    if (response.getData() instanceof User updatedUser) {
                        AppContext.setCurrentUser(updatedUser);
                        currentUser = updatedUser;
                        if (lblEmail != null) lblEmail.setText(currentUser.getEmail());
                        // Cập nhật avatar initials sau khi đổi tên (nếu có)
                        if (lblAvatarInitials != null)
                            lblAvatarInitials.setText(currentUser.getUserName().substring(0,1).toUpperCase());
                    }
                    NotificationUtil.showToast(response.getMessage(), rootPane, "success");
                } else {
                    NotificationUtil.showToast(response.getMessage(), rootPane, "error");
                }
            });
        });
    }

    @FXML
    public void onUpdateEmailClick(ActionEvent event) {
        String newEmail = txtNewEmail != null ? txtNewEmail.getText().trim() : "";
        if (newEmail.isEmpty() || !newEmail.contains("@")) {
            NotificationUtil.showToast("Email không hợp lệ!", rootPane, "warning");
            return;
        }
        ProfileUpdatePayload payload = new ProfileUpdatePayload(currentUser.getUserName(), newEmail, null, null);
        NetworkClient.getInstance().sendRequest(new Request(ActionType.UPDATE_PROFILE, payload));
        if (txtNewEmail != null) txtNewEmail.clear();
    }

    @FXML
    public void onChangePasswordClick(ActionEvent event) {
        String currentPass = txtCurrentPassword != null ? txtCurrentPassword.getText() : "";
        String newPass = txtNewPassword != null ? txtNewPassword.getText() : "";
        String confirmPass = txtConfirmNewPassword != null ? txtConfirmNewPassword.getText() : "";

        if (currentPass.isEmpty() || newPass.isEmpty() || confirmPass.isEmpty()) {
            NotificationUtil.showToast("Vui lòng điền đầy đủ thông tin mật khẩu!", rootPane, "warning");
            return;
        }
        if (newPass.length() < 6) {
            NotificationUtil.showToast("Mật khẩu mới phải có ít nhất 6 ký tự!", rootPane, "warning");
            return;
        }
        if (!newPass.equals(confirmPass)) {
            NotificationUtil.showToast("Mật khẩu xác nhận không khớp!", rootPane, "error");
            return;
        }

        ProfileUpdatePayload payload = new ProfileUpdatePayload(currentUser.getUserName(), null, currentPass, newPass);
        NetworkClient.getInstance().sendRequest(new Request(ActionType.UPDATE_PROFILE, payload));

        if (txtCurrentPassword != null) txtCurrentPassword.clear();
        if (txtNewPassword != null) txtNewPassword.clear();
        if (txtConfirmNewPassword != null) txtConfirmNewPassword.clear();
    }

    @FXML
    public void onToggleNotification(ActionEvent event) {
        if (event.getSource() instanceof ToggleButton tb) {
            applyToggleStyle(tb);
        }
    }

    private void applyToggleStyle(ToggleButton tb) {
        if (tb == null) return;
        if (tb.isSelected()) {
            tb.setStyle("-fx-background-color: #F5C518; -fx-background-radius: 20; "
                    + "-fx-min-width: 46; -fx-min-height: 24; -fx-cursor: hand; "
                    + "-fx-text-fill: transparent; -fx-font-size: 0;");
        } else {
            tb.setStyle("-fx-background-color: #333; -fx-background-radius: 20; "
                    + "-fx-min-width: 46; -fx-min-height: 24; -fx-cursor: hand; "
                    + "-fx-text-fill: transparent; -fx-font-size: 0;");
        }
    }

    @FXML
    public void onBackClick(ActionEvent event) {
        NetworkClient.getInstance().removeEventListener(LISTENER_KEY);
        try {
            // Always go back to UserProfile (which is the hub for account management)
            Parent root = FXMLLoader.load(getClass().getResource("/com/auction/view/UserProfile.fxml"));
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
            e.printStackTrace();
        }
    }
}
