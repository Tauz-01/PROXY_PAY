package com.proxipay.app;

import android.nfc.cardemulation.HostApduService;
import android.os.Bundle;
import android.util.Log;

import java.util.Arrays;

/**
 * HCE endpoint that hands the single-use tap token to an ISO-DEP-capable
 * terminal reader (e.g. PN532), replacing the manual {@code TOKEN <tapToken>}
 * serial paste. The HW-147C/Si512 terminal currently uses the serial paste.
 *
 * <p>Wire protocol (ProxiPay HCE v1)
 * <pre>
 *   AID              : F0 50 52 4F 58 49 50 41 59   ("F0" + "PROXIPAY")
 *   SELECT           : 00 A4 04 00 09 F050524F5849504159 00
 *                        -> 90 00            token is armed
 *                        -> 6A 82            no valid/unexpired token
 *   READ BINARY      : 00 B0 &lt;offHi&gt; &lt;offLo&gt; &lt;Le&gt;
 *                        -> &lt;data&gt; 90 00     Le=00 means 256 bytes
 *                        -> 6A 82            no valid/unexpired token
 *                        -> 6B 00            offset past the end of the payload
 *   Anything else    : 6D 00 / 67 00 / 6A 86
 * </pre>
 *
 * <p>Payload is US-ASCII and pipe separated:
 * {@code PROXIPAY1|<maxAmountPaise>|<ttlSeconds>|<tapToken>}.
 * It is ~100 bytes, so a single READ BINARY returns everything; the service
 * still honours offsets so a reader can chunk the read if it wants to.
 *
 * <p>The token is only served while {@link HceTokenVault} holds a live token,
 * and it is dropped as soon as the last byte has been returned.
 */
public class TapTokenHceService extends HostApduService {

    private static final String TAG = "ProxiPayHce";

    /** Must match res/xml/apduservice.xml. */
    public static final String AID_HEX = "F050524F5849504159";

    private static final byte[] AID = hex(AID_HEX);

    private static final byte[] SW_OK = {(byte) 0x90, 0x00};
    private static final byte[] SW_WRONG_LENGTH = {(byte) 0x67, 0x00};
    private static final byte[] SW_FILE_NOT_FOUND = {(byte) 0x6A, (byte) 0x82};
    private static final byte[] SW_WRONG_P1P2 = {(byte) 0x6A, (byte) 0x86};
    private static final byte[] SW_INS_NOT_SUPPORTED = {(byte) 0x6D, 0x00};
    private static final byte[] SW_WRONG_PARAMS = {(byte) 0x6B, 0x00};

    private static final int CLA_ISO = 0x00;
    private static final int INS_SELECT = 0xA4;
    private static final int INS_READ_BINARY = 0xB0;
    private static final int MAX_LE = 256;
    /** Android HCE short response APDUs carry at most 255 data bytes. */
    private static final int MAX_RESPONSE_DATA = 255;

    @Override
    public byte[] processCommandApdu(byte[] apdu, Bundle extras) {
        if (apdu == null || apdu.length < 4) {
            return SW_WRONG_LENGTH;
        }
        int cla = apdu[0] & 0xFF;
        int ins = apdu[1] & 0xFF;
        int p1 = apdu[2] & 0xFF;
        int p2 = apdu[3] & 0xFF;

        if (cla == CLA_ISO && ins == INS_SELECT) {
            return selectAid(apdu, p1, p2);
        }
        if (cla == CLA_ISO && ins == INS_READ_BINARY) {
            return readBinary(apdu, p1, p2);
        }

        Log.d(TAG, "Unsupported APDU CLA=" + cla + " INS=" + ins);
        return SW_INS_NOT_SUPPORTED;
    }

    @Override
    public void onDeactivated(int reason) {
        // Link loss during a tap is normal; keep the token until it is fully read
        // or expires. DEACTIVATION_DESELECTED simply ends the current exchange.
        Log.d(TAG, "HCE deactivated, reason=" + reason
                + (HceTokenVault.isActive() ? " (token still armed)" : " (no token)"));
    }

    private byte[] selectAid(byte[] apdu, int p1, int p2) {
        if (p1 != 0x04 || p2 != 0x00) {
            return SW_WRONG_P1P2;
        }
        int lc = apdu.length > 4 ? (apdu[4] & 0xFF) : 0;
        if (lc == 0 || apdu.length < 5 + lc) {
            return SW_WRONG_LENGTH;
        }
        byte[] selected = Arrays.copyOfRange(apdu, 5, 5 + lc);
        if (!Arrays.equals(selected, AID)) {
            return SW_FILE_NOT_FOUND;
        }
        if (HceTokenVault.snapshot() == null) {
            Log.d(TAG, "SELECT " + AID_HEX + " but no active tap token");
            return SW_FILE_NOT_FOUND;
        }
        Log.d(TAG, "SELECT " + AID_HEX + " accepted");
        return SW_OK;
    }

    private byte[] readBinary(byte[] apdu, int p1, int p2) {
        byte[] data = HceTokenVault.snapshot();
        if (data == null) {
            return SW_FILE_NOT_FOUND;
        }

        int le;
        if (apdu.length == 4) {
            le = MAX_LE;
        } else if (apdu.length == 5) {
            le = apdu[4] & 0xFF;
            if (le == 0) le = MAX_LE;
        } else {
            return SW_WRONG_LENGTH;
        }

        int offset = (p1 << 8) | p2;
        if (offset >= data.length) {
            return SW_WRONG_PARAMS;
        }

        int chunk = Math.min(Math.min(le, MAX_RESPONSE_DATA), data.length - offset);
        byte[] out = new byte[chunk + 2];
        System.arraycopy(data, offset, out, 0, chunk);
        out[chunk] = (byte) 0x90;
        out[chunk + 1] = 0x00;

        if (offset + chunk >= data.length) {
            // Single use: the terminal has the whole token, stop advertising it.
            HceTokenVault.markConsumed();
            Log.i(TAG, "Tap token delivered (" + data.length + " bytes), vault cleared");
        }
        return out;
    }

    private static byte[] hex(String value) {
        int length = value.length() / 2;
        byte[] out = new byte[length];
        for (int i = 0; i < length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
