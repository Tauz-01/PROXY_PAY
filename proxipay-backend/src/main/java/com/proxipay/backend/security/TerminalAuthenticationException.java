package com.proxipay.backend.security;

public class TerminalAuthenticationException extends RuntimeException {

    private final String reason;

    public TerminalAuthenticationException(String reason, String message) {
        super(message);
        this.reason = reason;
    }

    public String getReason() {
        return reason;
    }
}
