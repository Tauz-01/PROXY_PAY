package com.proxipay.app;

import android.content.Intent;
import android.nfc.cardemulation.HostApduService;
import android.os.Bundle;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * HCE endpoint that lets the phone itself act as a ProxiPay NFC card.
 *
 * <p>Registered as a {@link HostApduService} in the manifest and routed by
 * {@code res/xml/apduservice_card.xml} under the {@code payment} category so
 * ProxiPay appears in Android's Default NFC app / default payment app settings.
 *
 * <p>Wire protocol (ProxiPay Card HCE v1)
 * <pre>
 *   AID              : F0 01 02 03 04 05 06
 *   SELECT           : 00 A4 04 00 07 F0010203040506 [Le]
 *                        -> 90 00            AID selected, virtual card available
 *                        -> 6A 82            AID mismatch
 *   READ BINARY      : 00 B0 &lt;offHi&gt; &lt;offLo&gt; &lt;Le&gt;
 *                        -> &lt;ASCII hex UID&gt; 90 00   Le=00 means 256 bytes
 *                        -> 6B 00            offset past the end of the UID
 *   Anything else    : 6D 00 / 67 00 / 6A 86
 * </pre>
 *
 * <p>READ BINARY returns the phone's persistent virtual card UID as uppercase
 * ASCII hex (e.g. {@code F0A1B2C3D4E5F6}), the same opaque hex representation
 * the backend accepts for {@code nfcUid}. The terminal can therefore register
 * the phone as a card and later use it for payments through the existing
 * terminal APIs; the phone app never calls those terminal APIs itself.
 *
 * <p>Unlike the single-use tap-token service ({@link TapTokenHceService}, AID
 * {@code F050524F5849504159}), the virtual card UID is not consumed on read:
 * it behaves like a physical card and stays available until app data is
 * cleared. Enable/disable and ownership are still enforced by the backend.
 */
public class ProxiPayCardHceService extends HostApduService {

    private static final String TAG = "ProxiPayCardHce";

    /** Must match res/xml/apduservice_card.xml. */
    public static final String AID_HEX = "F0010203040506";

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

    /**
     * Cached ASCII payload. Building it on the first APDU (binder thread) keeps
     * the SharedPreferences read off the main thread, and caching avoids
     * re-encoding the UID on every command.
     */
    private volatile byte[] cachedPayload;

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
        Log.d(TAG, "HCE deactivated, reason=" + reason);
    }

    private byte[] selectAid(byte[] apdu, int p1, int p2) {
        if (p1 != 0x04 || (p2 != 0x00 && p2 != 0x0C)) {
            return SW_WRONG_P1P2;
        }
        if (apdu.length < 5) {
            return SW_WRONG_LENGTH;
        }
        int lc = apdu[4] & 0xFF;
        if (lc == 0 || apdu.length < 5 + lc) {
            return SW_WRONG_LENGTH;
        }
        byte[] selected = Arrays.copyOfRange(apdu, 5, 5 + lc);
        if (!Arrays.equals(selected, AID)) {
            return SW_FILE_NOT_FOUND;
        }
        Log.d(TAG, "SELECT " + AID_HEX + " accepted (phone-as-card)");
        if (Store.isSecurityEnabled(this)) {
            Intent intent = new Intent(this, PayActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            intent.putExtra("trigger_fingerprint", true);
            startActivity(intent);
        }
        return SW_OK;
    }

    private byte[] readBinary(byte[] apdu, int p1, int p2) {
        byte[] data = cardPayload();
        if (data.length == 0) {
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
        return out;
    }

    /** ASCII hex virtual card UID served by READ BINARY. */
    private byte[] cardPayload() {
        byte[] payload = cachedPayload;
        if (payload == null) {
            payload = HceCardIdentity.getUidHex(this).getBytes(StandardCharsets.US_ASCII);
            cachedPayload = payload;
        }
        return payload;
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
