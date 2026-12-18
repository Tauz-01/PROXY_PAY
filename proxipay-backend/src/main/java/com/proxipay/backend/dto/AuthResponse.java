package com.proxipay.backend.dto;

public record AuthResponse(
        String token,
        String tokenType,
        long expiresIn,
        UserResponse user,
        WalletResponse wallet
) {
}
