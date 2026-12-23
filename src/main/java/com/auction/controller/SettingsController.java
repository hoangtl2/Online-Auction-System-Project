package com.auction.controller;

import com.auction.utils.UIUtils;
import com.auction.utils.UserManager;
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
    private enum Update { EMAIL, PASSWORD }
    private Update pendingUpdate;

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
                if (response == null) return;
                if (UIUtils.handleForceLogout(response, currentUser, rootPane,
                        () -> NetworkClient.getInstance().removeEventListener(LISTENER_KEY))) return;
                String msg = response.getMessage();
                if (ControllerResponses.connectionFailed(msg)) pendingUpdate = null;
                if (UIUtils.handleConnectionEvent(response, rootPane, null)) return;

                if (ControllerResponses.isBalanceUpdate(msg)) {
                    String[] parts = msg.split("\\|", 2);
                    if (parts.length == 2 && currentUser.getUserName().equals(parts[1])
                            && response.getData() instanceof Double bal) {
                        if (currentUser instanceof Bidder bidder) bidder.setBalance(bal);
                        else if (currentUser instanceof Seller seller) seller.setBalance(bal);
                        if (lblBalance != null) lblBalance.setText(CurrencyFormatter.format(bal));
                    }
                    return;
                }
                if (pendingUpdate == null || ControllerResponses.isIgnoredBroadcast(msg)) return;
                if (response.getStatus() != StatusType.SUCCESS) {
                    if (response.getData() != null) return;
                    pendingUpdate = null;
                    NotificationUtil.showToast(msg, rootPane, "error");
                    return;
                }
                if (!(response.getData() instanceof User updatedUser)
                        || !currentUser.getUserName().equals(updatedUser.getUserName())) return;

                AppContext.setCurrentUser(updatedUser);
                currentUser = updatedUser;
                if (lblEmail != null) lblEmail.setText(currentUser.getEmail());
                if (pendingUpdate == Update.EMAIL) {
                    txtNewEmail.clear();
                } else {
                    txtCurrentPassword.clear();
                    txtNewPassword.clear();
                    txtConfirmNewPassword.clear();
                }
                pendingUpdate = null;
                NotificationUtil.showToast(msg, rootPane, "success");
            });
        });
    }

    @FXML
    public void onUpdateEmailClick(ActionEvent event) {
        if (pendingUpdate != null) return;
        String newEmail = txtNewEmail != null ? txtNewEmail.getText().trim() : "";
        if (!UserManager.isValidEmail(newEmail)) {
            NotificationUtil.showToast("Email không hợp lệ!", rootPane, "warning");
            return;
        }
        pendingUpdate = Update.EMAIL;
        ProfileUpdatePayload payload = new ProfileUpdatePayload(currentUser.getUserName(), newEmail, null, null);
        NetworkClient.getInstance().sendRequest(new Request(ActionType.UPDATE_PROFILE, payload));
    }

    @FXML
    public void onChangePasswordClick(ActionEvent event) {
        if (pendingUpdate != null) return;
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

        pendingUpdate = Update.PASSWORD;
        ProfileUpdatePayload payload = new ProfileUpdatePayload(currentUser.getUserName(), null, currentPass, newPass);
        NetworkClient.getInstance().sendRequest(new Request(ActionType.UPDATE_PROFILE, payload));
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
