package com.proxipay.backend.service;

public class PaymentAuthorizationException extends RuntimeException {

    private final String reason;

    public PaymentAuthorizationException(String reason, String message) {
        super(message);
        this.reason = reason;
    }

    public String getReason() {
        return reason;
    }
}
