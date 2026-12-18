package com.proxipay.backend.dto;

import com.proxipay.backend.entity.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Response designed for the ESP32 OLED and DFPlayer Mini. The status field is
 * authoritative; the display and announce fields are ready-to-show/speak text.
 */
public record TerminalPaymentResponse(
        PaymentStatus status,
        String reason,
        String message,
        UUID transactionId,
        String transactionReference,
        String paymentReference,
        String terminalId,
        String terminalName,
        BigDecimal amount,
        BigDecimal balance,
        Instant timestamp,
        long timestampEpochMs,
        boolean duplicate,
        String displayMessage,
        String announceMessage
) {

    public static TerminalPaymentResponse unauthorized(
            String terminalId,
            String reason,
            String message
    ) {
        Instant now = Instant.now();
        return new TerminalPaymentResponse(
                PaymentStatus.UNAUTHORIZED,
                reason,
                message,
                null,
                null,
                null,
                terminalId,
                null,
                null,
                null,
                now,
                now.toEpochMilli(),
                false,
                "TERMINAL UNAUTHORIZED",
                "Terminal not authorized."
        );
    }

    public static TerminalPaymentResponse failed(
            String terminalId,
            String reason,
            String message
    ) {
        Instant now = Instant.now();
        return new TerminalPaymentResponse(
                PaymentStatus.FAILED,
                reason,
                message,
                null,
                null,
                null,
                terminalId,
                null,
                null,
                null,
                now,
                now.toEpochMilli(),
                false,
                "PAYMENT FAILED",
                "Payment failed. Please try again."
        );
    }
}
