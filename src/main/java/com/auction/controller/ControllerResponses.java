package com.auction.controller;

import com.auction.protocol.Response;
import com.auction.protocol.StatusType;

final class ControllerResponses {
    static final String CONNECTION_ERROR = "❌ Chưa kết nối tới máy chủ. Vui lòng kiểm tra server và thử lại.";

    private ControllerResponses() {}

    static boolean connectionFailed(String msg) {
        return "CONNECTION_LOST".equals(msg) || "CONNECTION_FAILED".equals(msg);
    }

    static boolean isBalanceUpdate(String msg) {
        return msg != null && (msg.startsWith("BIDDER_BALANCE_UPDATE|")
                || msg.startsWith("BIDDER_REFUND|") || msg.startsWith("SELLER_BALANCE_UPDATE|"));
    }

    static boolean isIgnoredBroadcast(String msg) {
        if (msg == null) return false;
        return msg.startsWith("AUCTION_") || msg.startsWith("UPDATE_AUCTION")
                || msg.startsWith("BIDDER_") || msg.startsWith("SELLER_")
                || msg.startsWith("DUYỆT_OK|") || msg.startsWith("TỪ_CHỐI_OK|")
                || msg.startsWith("AUTOBID_") || msg.startsWith("FORCE_LOGOUT|")
                || msg.equals("Đặt giá thành công!") || msg.equals("CONNECTION_RESTORED")
                || msg.equals(Response.LOGGED_OUT);
    }

    static boolean isAuthReply(Response response, Class<?> successType) {
        if (response == null || isIgnoredBroadcast(response.getMessage())) return false;
        if (connectionFailed(response.getMessage())) return true;
        if (response.getStatus() != StatusType.SUCCESS) return response.getData() == null;
        return successType == Void.class ? response.getData() == null : successType.isInstance(response.getData());
    }
}
