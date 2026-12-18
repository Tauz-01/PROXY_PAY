package com.proxipay.backend.dto;

import java.math.BigDecimal;

/**
 * Tap authorization waiting to be picked up by the demo terminal after the
 * customer confirms with fingerprint in the phone app.
 */
public record PendingTapTokenResponse(
        String token,
        BigDecimal maxAmount,
        long expiresInSeconds
) {
}
