package com.proxipay.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.nfc.NfcAdapter;

/**
 * Detects whether this device can actually talk to an ISO-DEP terminal reader
 * (e.g. PN532) over NFC card emulation (HCE).
 *
 * <p>Emulators report neither {@code FEATURE_NFC} nor
 * {@code FEATURE_NFC_HOST_CARD_EMULATION}, so the Pay screen falls back to the
 * serial "Copy token" bench flow there.
 */
public final class HceSupport {

    private HceSupport() {
    }

    /** True when NFC hardware exists, HCE is supported and NFC is switched on. */
    public static boolean isHceAvailable(Context context) {
        PackageManager pm = context.getPackageManager();
        if (!pm.hasSystemFeature(PackageManager.FEATURE_NFC)) return false;
        if (!pm.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)) return false;
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
        return adapter != null && adapter.isEnabled();
    }

    /** True when the phone has an NFC radio at all. */
    public static boolean hasNfcHardware(Context context) {
        return context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_NFC);
    }

    /** Short, user facing explanation of why tapping is unavailable. */
    public static String unavailableReason(Context context) {
        PackageManager pm = context.getPackageManager();
        if (!pm.hasSystemFeature(PackageManager.FEATURE_NFC)) {
            return "This device has no NFC (emulators cannot emulate a tap card).";
        }
        if (!pm.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)) {
            return "This device does not support NFC card emulation (HCE).";
        }
        return "NFC is turned off. Enable NFC in Settings to tap the terminal.";
    }
}
