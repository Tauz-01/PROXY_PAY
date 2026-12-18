package com.proxipay.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;
import java.util.Locale;

/**
 * Stable virtual card UID used by {@link ProxiPayCardHceService} so the phone
 * itself can act as a ProxiPay NFC card.
 *
 * <p>Rules:
 * <ul>
 *   <li>Generated once per app install with {@link SecureRandom} (7 bytes:
 *       first byte 0xF0 marks a ProxiPay HCE card, the rest random) and
 *       stored uppercase hex, matching the backend's opaque hex UID rules.</li>
 *   <li>Kept in its own preferences file ({@code proxipay_hce}) so logging out
 *       or switching the backend URL does not silently change the phone's
 *       card UID. Only clearing app data / uninstalling resets it.</li>
 *   <li>The UID is public card data (like a physical card's UID); payment
 *       authorization still requires the backend issues and validates the
 *       single-use tap token, and the card must be registered/active in the
 *       backend.</li>
 * </ul>
 */
public final class HceCardIdentity {

    private static final String PREFS = "proxipay_hce";
    private static final String KEY_UID = "virtual_card_uid";

    private static final Object LOCK = new Object();
    private static volatile String cachedUid;

    private HceCardIdentity() {
    }

    /** Returns the phone's persistent virtual card UID as uppercase hex. */
    public static String getUidHex(Context context) {
        String uid = cachedUid;
        if (uid != null) return uid;
        synchronized (LOCK) {
            if (cachedUid != null) return cachedUid;
            SharedPreferences sp = context.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            uid = sp.getString(KEY_UID, null);
            if (!isValidHexUid(uid)) {
                uid = generateUid();
                sp.edit().putString(KEY_UID, uid).apply();
            }
            cachedUid = uid;
            return uid;
        }
    }

    /** Generates a 7-byte (14 hex chars) ProxiPay virtual card UID. */
    private static String generateUid() {
        byte[] bytes = new byte[7];
        new SecureRandom().nextBytes(bytes);
        bytes[0] = (byte) 0xF0;
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02X", b & 0xFF));
        }
        return sb.toString();
    }

    /** Even-length hex, 4..64 chars, same shape the backend accepts for nfcUid. */
    static boolean isValidHexUid(String uid) {
        if (uid == null) return false;
        String value = uid.trim();
        if (value.length() < 4 || value.length() > 64 || value.length() % 2 != 0) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f');
            if (!hex) return false;
        }
        return true;
    }
}
