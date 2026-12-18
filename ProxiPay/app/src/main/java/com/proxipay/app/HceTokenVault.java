package com.proxipay.app;

import java.nio.charset.StandardCharsets;

/**
 * In-memory, single-use holder for the tap token that is currently exposed over
 * NFC/HCE.
 *
 * <p>Security rules enforced here:
 * <ul>
 *   <li>The token is never written to SharedPreferences, files or logs.</li>
 *   <li>Only one token can be active at a time; activating a new one replaces it.</li>
 *   <li>The token self-expires based on the backend {@code expiresInSeconds}.</li>
 *   <li>It is dropped as soon as the terminal has read it completely
 *       ({@link #markConsumed()}) or when the Pay screen goes away
 *       ({@link #clear()}).</li>
 * </ul>
 *
 * <p>Because the holder is static, the token only lives as long as the app
 * process. That is exactly what we want: if the process dies the HCE service
 * answers "no token" until the user confirms on the Pay screen again.
 */
public final class HceTokenVault {

    /**
     * Wire version prefix. The ESP32 firmware splits the payload on '|' and reads
     * the 4th field as the token, so keep this format stable.
     */
    public static final String PAYLOAD_VERSION = "PROXIPAY1";

    /** Safety margin so the reader never receives a token the backend already expired. */
    private static final long EXPIRY_SAFETY_MARGIN_MS = 1000L;

    private static final Object LOCK = new Object();

    /** ASCII payload bytes, or null when nothing is being exposed. */
    private static byte[] payload;
    private static long expiresAtMillis;

    private HceTokenVault() {
    }

    /**
     * Starts exposing a freshly created tap token.
     *
     * @param token           single-use token from POST /api/payments/tap-tokens
     * @param maxAmount       backend maxAmount for this token (currency units)
     * @param expiresInSeconds backend expiresInSeconds for this token
     */
    public static void activate(String token, double maxAmount, long expiresInSeconds) {
        if (token == null || token.isEmpty() || expiresInSeconds <= 0) {
            clear();
            return;
        }
        long paise = Math.round(maxAmount * 100.0d);
        String text = PAYLOAD_VERSION + "|" + paise + "|" + expiresInSeconds + "|" + token;
        byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        long expiry = System.currentTimeMillis() + (expiresInSeconds * 1000L)
                - EXPIRY_SAFETY_MARGIN_MS;
        synchronized (LOCK) {
            payload = bytes;
            expiresAtMillis = expiry;
        }
    }

    /**
     * Returns the live payload bytes, or null when no valid token is active.
     * Expired tokens are dropped on the way out. The returned array is owned by
     * this class: callers must not modify it.
     */
    public static byte[] snapshot() {
        synchronized (LOCK) {
            if (payload == null) return null;
            if (System.currentTimeMillis() >= expiresAtMillis) {
                reset();
                return null;
            }
            return payload;
        }
    }

    public static boolean isActive() {
        return snapshot() != null;
    }

    /** Milliseconds until the token expires, or 0 when nothing is active. */
    public static long remainingMillis() {
        synchronized (LOCK) {
            if (payload == null) return 0L;
            long left = expiresAtMillis - System.currentTimeMillis();
            if (left <= 0L) {
                reset();
                return 0L;
            }
            return left;
        }
    }

    /** The terminal finished reading the token: single use, so drop it now. */
    public static void markConsumed() {
        synchronized (LOCK) {
            reset();
        }
    }

    /** Drops the token immediately (Pay screen left, user cancelled, new token, ...). */
    public static void clear() {
        synchronized (LOCK) {
            reset();
        }
    }

    private static void reset() {
        payload = null;
        expiresAtMillis = 0L;
    }
}
