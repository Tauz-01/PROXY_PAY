package com.proxipay.backend.entity;

import java.util.Locale;

/**
 * The five demo top-up providers shown by the Android app.
 *
 * <p>The JSON creator deliberately accepts both the app's display labels
 * ("Pay with UPI", "Google Pay", "BHIM UPI", ...) and canonical names
 * ("UPI", "GOOGLE_PAY", "BHIM_UPI", ...).</p>
 */
public enum PaymentProvider {
    UPI("UPI"),
    PHONEPE("PhonePe"),
    GOOGLE_PAY("Google Pay"),
    BHIM_UPI("BHIM UPI"),
    PAYTM("Paytm"),
    TERMINAL_NFC("NFC Terminal"),
    GOOPTION_TAG("Gooption Card");

    private final String displayName;

    PaymentProvider(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public boolean isTopUpProvider() {
        return this != TERMINAL_NFC && this != GOOPTION_TAG;
    }

    public static PaymentProvider fromApiValue(String value) {
        return fromJson(value);
    }

    @com.fasterxml.jackson.annotation.JsonCreator
    public static PaymentProvider fromJson(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim()
                .toUpperCase(Locale.ROOT)
                .replace('-', '_')
                .replace(' ', '_');

        if (normalized.startsWith("PAY_WITH_")) {
            normalized = normalized.substring("PAY_WITH_".length());
        }

        return switch (normalized) {
            case "UPI" -> UPI;
            case "PHONEPE", "PHONE_PE" -> PHONEPE;
            case "GOOGLE_PAY", "GOOGLEPAY", "GPAY" -> GOOGLE_PAY;
            case "BHIM_UPI", "BHIM", "BHIMUPI" -> BHIM_UPI;
            case "PAYTM", "PAY_TM" -> PAYTM;
            case "TERMINAL_NFC", "TERMINAL", "NFC" -> TERMINAL_NFC;
            case "GOOPTION_TAG", "GOOPTION", "GOOPTION_CARD" -> GOOPTION_TAG;
            default -> throw new IllegalArgumentException(
                    "Unsupported payment provider '" + value
                            + "'. Use UPI, PHONEPE, GOOGLE_PAY, BHIM_UPI or PAYTM.");
        };
    }

    @com.fasterxml.jackson.annotation.JsonValue
    public String toJson() {
        return name();
    }
}
