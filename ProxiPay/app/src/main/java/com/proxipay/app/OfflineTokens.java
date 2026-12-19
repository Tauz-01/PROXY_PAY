package com.proxipay.app;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * In-memory pool of pre-authorized tap tokens used when the phone has no
 * internet at payment time.
 *
 * <p>The app fills this while it is online (see PayActivity.prefetchOfflineToken)
 * and takes one when the network is gone. Entries are single-use and dropped as
 * soon as they expire, with a safety margin so the terminal never receives an
 * already-expired token.
 *
 * <p>Tokens are deliberately never written to disk: they stay as sensitive as
 * the live tap token in {@link HceTokenVault}.
 */
public final class OfflineTokens {

    public static final class Entry {
        public final String token;
        public final double maxAmount;
        public final long expiresAtMillis;

        Entry(String token, double maxAmount, long expiresAtMillis) {
            this.token = token;
            this.maxAmount = maxAmount;
            this.expiresAtMillis = expiresAtMillis;
        }

        /** Whole seconds left, already reduced by the safety margin. */
        public long remainingSeconds() {
            long left = expiresAtMillis - System.currentTimeMillis();
            return left <= 0 ? 0 : left / 1000L;
        }
    }

    private static final Object LOCK = new Object();
    private static final ArrayDeque<Entry> QUEUE = new ArrayDeque<>();
    private static final int MAX_ENTRIES = 2;
    private static final long SAFETY_MARGIN_MS = 3000L;

    private OfflineTokens() {
    }

    public static void add(String token, double maxAmount, long ttlSeconds) {
        if (token == null || token.isEmpty() || ttlSeconds <= 0) return;
        long expiresAt = System.currentTimeMillis() + ttlSeconds * 1000L - SAFETY_MARGIN_MS;
        if (expiresAt <= System.currentTimeMillis()) return;
        synchronized (LOCK) {
            purgeLocked();
            if (QUEUE.size() >= MAX_ENTRIES) QUEUE.removeLast();
            QUEUE.addFirst(new Entry(token, maxAmount, expiresAt));
        }
    }

    /** Removes and returns the smallest unexpired token that covers {@code amount}. */
    public static Entry take(double amount) {
        synchronized (LOCK) {
            purgeLocked();
            Entry best = null;
            for (Entry entry : QUEUE) {
                if (entry.maxAmount < amount) continue;
                if (best == null || entry.maxAmount < best.maxAmount) best = entry;
            }
            if (best != null) QUEUE.remove(best);
            return best;
        }
    }

    public static boolean hasUsable(double amount) {
        synchronized (LOCK) {
            purgeLocked();
            for (Entry entry : QUEUE) {
                if (entry.maxAmount >= amount) return true;
            }
            return false;
        }
    }

    public static int size() {
        synchronized (LOCK) {
            purgeLocked();
            return QUEUE.size();
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            QUEUE.clear();
        }
    }

    private static void purgeLocked() {
        long now = System.currentTimeMillis();
        for (Iterator<Entry> it = QUEUE.iterator(); it.hasNext(); ) {
            if (it.next().expiresAtMillis <= now) it.remove();
        }
    }
}
