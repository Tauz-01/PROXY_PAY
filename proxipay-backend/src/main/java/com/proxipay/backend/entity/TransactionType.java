package com.proxipay.backend.entity;

import java.util.Locale;

public enum TransactionType {
    ADD_MONEY("ADD"),
    PAYMENT("PAY");

    private final String apiValue;

    TransactionType(String apiValue) {
        this.apiValue = apiValue;
    }

    public String getApiValue() {
        return apiValue;
    }

    public static TransactionType fromApiValue(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "ADD", "ADD_MONEY", "TOPUP", "TOP_UP" -> ADD_MONEY;
            case "PAY", "PAYMENT" -> PAYMENT;
            default -> throw new IllegalArgumentException(
                    "Unsupported transaction type '" + value + "'. Use ADD or PAY.");
        };
    }
}
