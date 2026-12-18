package com.proxipay.backend.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * ASCII-only messages for a 128x64 OLED and a DFPlayer Mini TTS track.
 */
public final class TerminalMessages {

    private TerminalMessages() {
    }

    public static String money(BigDecimal amount) {
        return "Rs." + amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    public static String successDisplay(String terminalName, BigDecimal amount) {
        return "PAYMENT OK\n" + money(amount) + "\n" + truncate(terminalName, 20);
    }

    public static String successAnnounce(String terminalName, BigDecimal amount) {
        return "Payment of " + plainRupees(amount) + " rupees successful at "
                + safe(terminalName) + ".";
    }

    public static String insufficientDisplay(BigDecimal balance) {
        return "LOW BALANCE\nBalance " + money(balance) + "\nPlease add money";
    }

    public static String insufficientAnnounce() {
        return "Insufficient balance. Please add money and try again.";
    }

    public static String duplicateDisplay(String paymentReference) {
        return "ALREADY PAID\nRef " + truncate(paymentReference, 18);
    }

    public static String duplicateAnnounce() {
        return "This payment was already processed. No money was deducted.";
    }

    public static String unauthorizedDisplay(String shortReason) {
        return "NOT AUTHORIZED\n" + truncate(shortReason, 20);
    }

    public static String unauthorizedAnnounce() {
        return "Payment not authorized. Please tap your phone again.";
    }

    public static String failedDisplay(String shortReason) {
        return "PAYMENT FAILED\n" + truncate(shortReason, 20);
    }

    public static String failedAnnounce() {
        return "Payment failed. Please try again.";
    }

    public static String blockedDisplay() {
        return "CARD BLOCKED\nUnblock in app";
    }

    public static String blockedAnnounce() {
        return "Your card is blocked. Please unblock it in the app.";
    }

    public static String limitDisplay() {
        return "DAILY LIMIT\nReached";
    }

    public static String limitAnnounce() {
        return "Daily spending limit reached. Please try again tomorrow.";
    }

    private static String plainRupees(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "the terminal" : value;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }
}
