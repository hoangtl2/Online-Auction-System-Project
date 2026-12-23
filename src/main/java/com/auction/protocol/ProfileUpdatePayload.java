package com.auction.protocol;

import java.io.Serializable;

public record ProfileUpdatePayload(String username, String newEmail, String currentPassword,
                                   String newPassword) implements Serializable {}
