package com.proxipay.backend.util;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Treats an NFC card UID as an opaque hexadecimal string. The backend does not
 * know or care whether the UID came from an HW-147C/Si512, a PN532 or any other
 * reader. It only normalises the representation so the same card always maps to
 * the same row.
 */
public final class NfcUid {

    /**
     * 4-64 hex characters, even length. This covers 2-32 byte UIDs while still
     * rejecting arbitrary text. Card type and reader model are not interpreted.
     */
    private static final Pattern HEX_UID = Pattern.compile("^[0-9A-Fa-f]{4,64}$");

    private NfcUid() {
    }

    /**
     * @return uppercase, trimmed UID, or {@code null} when the input is null/blank
     * @throws IllegalArgumentException when the value is not an even-length hex UID
     */
    public static String normalize(String rawUid) {
        if (rawUid == null) {
            return null;
        }
        String value = rawUid.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (!HEX_UID.matcher(value).matches() || value.length() % 2 != 0) {
            throw new IllegalArgumentException(
                    "NFC UID must be an even-length hexadecimal string between 4 and 64 characters"
            );
        }
        return value.toUpperCase(Locale.ROOT);
    }

    public static String normalizeRequired(String rawUid) {
        String value = normalize(rawUid);
        if (value == null) {
            throw new IllegalArgumentException("NFC UID is required");
        }
        return value;
    }
}
