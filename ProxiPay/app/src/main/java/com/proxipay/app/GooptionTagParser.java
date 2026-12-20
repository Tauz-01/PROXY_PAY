package com.proxipay.app;

import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.Tag;
import android.nfc.tech.Ndef;

import org.json.JSONObject;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Reads a Gooption NFC card/tag and extracts the payment details stored on it.
 *
 * <p>Supported NDEF payloads (any one record is enough):
 * <ul>
 *   <li>Text / JSON: {@code {"merchant":"Cafe","amount":50,"tagId":"TAG-1"}}</li>
 *   <li>URI (RTD_URI / absolute URI):
 *       {@code proxipay://pay?merchant=Cafe&amount=50&tag=TAG-1} or
 *       {@code https://gooption.example/pay?merchant=Cafe&amount=50}</li>
 *   <li>Key/value text: {@code merchant=Cafe\namount=50\ntagId=TAG-1}</li>
 *   <li>Pipe text: {@code GOOPTION|Cafe|50|TAG-1}</li>
 * </ul>
 * UPI-style keys ({@code pn}, {@code am}) are accepted too. When the tag does
 * not carry a tag id, the NFC UID is used instead.
 */
public final class GooptionTagParser {

    private static final String[] URI_PREFIXES = {
            "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:",
            "ftp://anonymous:anonymous@", "ftp://ftp.", "ftps://", "sftp://", "smb://",
            "nfs://", "ftp://", "dav://", "news:", "telnet://", "imap:", "rtsp://",
            "urn:", "pop:", "sip:", "sips:", "tftp:", "btspp://", "btl2cap://",
            "btgoep://", "tcpobex://", "irdaobex://", "file://", "urn:epc:id:",
            "urn:epc:tag:", "urn:epc:pat:", "urn:epc:raw:", "urn:epc:", "urn:nfc:"
    };

    private static final String[] MERCHANT_KEYS = {
            "merchant", "merchantname", "merchant_name", "payee", "name", "pn", "to", "store",
            "pa", "vpa"
    };
    private static final String[] AMOUNT_KEYS = {
            "amount", "amt", "am", "price", "total"
    };
    private static final String[] TAG_KEYS = {
            "tagid", "tag_id", "tag", "tid", "cardid", "card_id", "id"
    };

    private GooptionTagParser() {
    }

    public static final class Result {
        public final String merchant;
        public final Double amount;
        public final String tagId;
        public final String uid;
        public final String raw;
        public final String techs;

        public Result(String merchant, Double amount, String tagId, String uid, String raw,
                      String techs) {
            this.merchant = merchant;
            this.amount = amount;
            this.tagId = tagId;
            this.uid = uid;
            this.raw = raw;
            this.techs = techs == null ? "" : techs;
        }

        public boolean hasMerchant() {
            return merchant != null && !merchant.trim().isEmpty();
        }

        public boolean hasAmount() {
            return amount != null && Double.isFinite(amount) && amount > 0;
        }

        public boolean hasDetails() {
            return hasMerchant() && hasAmount();
        }
    }

    /** Reads NDEF from a discovered tag. Never throws; unknown tags yield an empty Result. */
    public static Result parse(Tag tag, String fallbackUid) {
        String uid = fallbackUid == null ? "" : fallbackUid;
        String techs = describeTechs(tag);
        List<String> candidates = new ArrayList<>();
        if (tag != null) {
            Ndef ndef = Ndef.get(tag);
            if (ndef != null) {
                // The platform already read the NDEF message during tag
                // discovery; use it directly to avoid a second connection.
                NdefMessage cached = ndef.getCachedNdefMessage();
                if (cached != null) {
                    collectRecords(cached, candidates);
                } else {
                    for (int attempt = 0; attempt < 2 && candidates.isEmpty(); attempt++) {
                        try {
                            ndef.connect();
                            NdefMessage message = ndef.getNdefMessage();
                            collectRecords(message, candidates);
                        } catch (Exception ignored) {
                            // Unformatted, locked or unreadable tag: fall back to UID only.
                        } finally {
                            try {
                                ndef.close();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            }
        }
        return parseCandidates(candidates, uid, techs);
    }

    private static void collectRecords(NdefMessage message, List<String> candidates) {
        if (message == null) return;
        for (NdefRecord record : message.getRecords()) {
            String text = recordToText(record);
            if (text != null && !text.trim().isEmpty()) {
                candidates.add(text.trim());
            }
        }
    }

    private static String describeTechs(Tag tag) {
        if (tag == null) return "";
        String[] list = tag.getTechList();
        if (list == null || list.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (String name : list) {
            if (name == null) continue;
            int dot = name.lastIndexOf('.');
            String shortName = dot >= 0 ? name.substring(dot + 1) : name;
            if (shortName.equals("NfcA") || shortName.equals("NfcB") || shortName.equals("NfcF")
                    || shortName.equals("NfcV") || shortName.equals("MifareUltralight")) {
                continue;
            }
            if (sb.length() > 0) sb.append(',');
            sb.append(shortName);
        }
        return sb.toString();
    }

    /** Parses an already-read tag payload (also used by the in-app demo fill). */
    public static Result parsePayload(String payload, String fallbackUid) {
        List<String> candidates = new ArrayList<>();
        if (payload != null && !payload.trim().isEmpty()) {
            candidates.add(payload.trim());
        }
        return parseCandidates(candidates, fallbackUid == null ? "" : fallbackUid, "");
    }

    private static Result parseCandidates(List<String> candidates, String uid, String techs) {
        Holder holder = new Holder();
        StringBuilder raw = new StringBuilder();
        for (String candidate : candidates) {
            if (raw.length() > 0) raw.append('\n');
            raw.append(candidate);
            mergeFromString(candidate, holder);
        }
        String merchant = holder.merchant == null ? null : holder.merchant.trim();
        if (merchant != null && merchant.isEmpty()) merchant = null;
        String tagId = holder.tagId == null ? "" : holder.tagId.trim();
        if (tagId.isEmpty()) tagId = uid;
        return new Result(merchant, holder.amount, tagId, uid, raw.toString(), techs);
    }

    private static void mergeFromString(String text, Holder holder) {
        if (text == null) return;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return;
        if (trimmed.startsWith("{")) {
            tryJson(trimmed, holder);
        } else if (trimmed.startsWith("merchant\"") || trimmed.startsWith("amount\"")
                || trimmed.startsWith("tagId\"") || trimmed.startsWith("amt\"")) {
            // Tolerate tags written by older firmware that dropped the leading '{"'.
            tryJson("{\"" + trimmed, holder);
        } else if (trimmed.startsWith("\"merchant") || trimmed.startsWith("\"amount")
                || trimmed.startsWith("\"tagId") || trimmed.startsWith("\"amt")) {
            tryJson("{" + trimmed, holder);
        }
        tryUri(trimmed, holder);
        tryKeyValue(trimmed, holder);
        tryPipe(trimmed, holder);
    }

    private static void tryJson(String text, Holder holder) {
        try {
            JSONObject obj = new JSONObject(text);
            String merchant = firstNonBlank(obj,
                    "merchant", "merchantName", "merchant_name", "payee", "name", "pn", "to", "store");
            if (merchant != null) holder.offerMerchant(merchant);

            Object amountRaw = firstValue(obj, "amount", "amt", "am", "price", "total");
            Double amount = amountRaw instanceof Number
                    ? ((Number) amountRaw).doubleValue()
                    : parseAmount(amountRaw == null ? null : String.valueOf(amountRaw));
            if (amount != null) holder.offerAmount(amount);

            String tagId = firstNonBlank(obj,
                    "tagId", "tag_id", "tag", "tid", "cardId", "card_id", "id");
            if (tagId != null) holder.offerTagId(tagId);
        } catch (Exception ignored) {
        }
    }

    private static void tryUri(String text, Holder holder) {
        String query = null;
        int q = text.indexOf('?');
        if (q >= 0) {
            query = text.substring(q + 1);
        } else if (text.contains("=") && !text.contains("\n")) {
            query = text;
        }
        if (query == null) return;
        int hash = query.indexOf('#');
        if (hash >= 0) query = query.substring(0, hash);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String key = decode(pair.substring(0, eq)).trim().toLowerCase(Locale.US);
            String value = decode(pair.substring(eq + 1)).trim();
            applyKeyValue(key, value, holder);
        }
    }

    private static void tryKeyValue(String text, Holder holder) {
        for (String line : text.split("[\\r\\n;&]+")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim().toLowerCase(Locale.US);
            String value = line.substring(eq + 1).trim();
            if (key.startsWith("gooption") && key.contains(".")) {
                key = key.substring(key.indexOf('.') + 1);
            }
            applyKeyValue(key, value, holder);
        }
    }

    private static void tryPipe(String text, Holder holder) {
        if (!text.contains("|")) return;
        String[] parts = text.split("\\|");
        if (parts.length < 3) return;
        int offset = 0;
        String first = parts[0].trim().toLowerCase(Locale.US);
        if (first.equals("gooption") || first.equals("gooption_tag") || first.equals("proxipay")
                || first.equals("pay") || first.equals("tag")) {
            offset = 1;
        }
        if (offset + 1 >= parts.length) return;
        holder.offerMerchant(parts[offset].trim());
        Double amount = parseAmount(parts[offset + 1]);
        if (amount != null) holder.offerAmount(amount);
        if (offset + 2 < parts.length) {
            String tagId = parts[offset + 2].trim();
            if (!tagId.isEmpty()) holder.offerTagId(tagId);
        }
    }

    private static void applyKeyValue(String key, String value, Holder holder) {
        if (key == null || key.isEmpty() || value == null || value.isEmpty()) return;
        if (matches(key, MERCHANT_KEYS)) {
            holder.offerMerchant(value);
        } else if (matches(key, AMOUNT_KEYS)) {
            Double amount = parseAmount(value);
            if (amount != null) holder.offerAmount(amount);
        } else if (matches(key, TAG_KEYS)) {
            holder.offerTagId(value);
        }
    }

    private static boolean matches(String key, String[] keys) {
        for (String candidate : keys) {
            if (candidate.equals(key)) return true;
        }
        return false;
    }

    private static String decode(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return raw;
        }
    }

    private static String firstNonBlank(JSONObject obj, String... keys) {
        for (String key : keys) {
            if (obj.has(key) && !obj.isNull(key)) {
                String value = obj.optString(key, "").trim();
                if (!value.isEmpty()) return value;
            }
        }
        return null;
    }

    private static Object firstValue(JSONObject obj, String... keys) {
        for (String key : keys) {
            if (obj.has(key) && !obj.isNull(key)) {
                Object value = obj.opt(key);
                if (value != null) return value;
            }
        }
        return null;
    }

    public static Double parseAmount(String raw) {
        if (raw == null) return null;
        String cleaned = raw.trim()
                .replace(",", "")
                .replace("\u20B9", "")
                .replace("INR", "")
                .replace("Rs.", "")
                .replace("rs.", "")
                .replace("Rs", "")
                .replace("rs", "")
                .trim();
        if (cleaned.isEmpty()) return null;
        try {
            double value = Double.parseDouble(cleaned);
            if (!Double.isFinite(value) || value <= 0) return null;
            return Math.round(value * 100.0) / 100.0;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String recordToText(NdefRecord record) {
        try {
            short tnf = record.getTnf();
            byte[] type = record.getType();
            byte[] payload = record.getPayload();
            if (payload == null) return null;

            if (tnf == NdefRecord.TNF_WELL_KNOWN) {
                if (Arrays.equals(type, NdefRecord.RTD_TEXT)) {
                    if (payload.length == 0) return null;
                    int status = payload[0] & 0xFF;
                    int langLength = status & 0x3F;
                    int start = 1 + langLength;
                    if (start > payload.length) return null;
                    java.nio.charset.Charset charset = (status & 0x80) != 0
                            ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8;
                    return new String(payload, start, payload.length - start, charset);
                }
                if (Arrays.equals(type, NdefRecord.RTD_URI)) {
                    return decodeUriPayload(payload);
                }
                if (Arrays.equals(type, NdefRecord.RTD_SMART_POSTER)) {
                    NdefMessage nested = new NdefMessage(payload);
                    StringBuilder sb = new StringBuilder();
                    for (NdefRecord nestedRecord : nested.getRecords()) {
                        String text = recordToText(nestedRecord);
                        if (text != null && !text.trim().isEmpty()) {
                            if (sb.length() > 0) sb.append('\n');
                            sb.append(text);
                        }
                    }
                    return sb.toString();
                }
            } else if (tnf == NdefRecord.TNF_ABSOLUTE_URI) {
                return new String(payload, StandardCharsets.UTF_8);
            } else if (tnf == NdefRecord.TNF_MIME_MEDIA) {
                String mime = new String(type, StandardCharsets.UTF_8).toLowerCase(Locale.US);
                if (mime.contains("json") || mime.startsWith("text/")) {
                    return new String(payload, StandardCharsets.UTF_8);
                }
            } else if (tnf == NdefRecord.TNF_EXTERNAL_TYPE) {
                String ext = new String(type, StandardCharsets.UTF_8).toLowerCase(Locale.US);
                if (ext.contains("gooption") || ext.contains("json") || ext.contains("text")) {
                    return new String(payload, StandardCharsets.UTF_8);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String decodeUriPayload(byte[] payload) {
        if (payload.length == 0) return null;
        int prefixIndex = payload[0] & 0xFF;
        String prefix = prefixIndex < URI_PREFIXES.length ? URI_PREFIXES[prefixIndex] : "";
        String rest = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
        return prefix + rest;
    }

    private static final class Holder {
        String merchant;
        Double amount;
        String tagId;

        void offerMerchant(String value) {
            if (merchant == null && value != null && !value.trim().isEmpty()) {
                merchant = value.trim();
            }
        }

        void offerAmount(Double value) {
            if (amount == null && value != null && Double.isFinite(value) && value > 0) {
                amount = value;
            }
        }

        void offerTagId(String value) {
            if (tagId == null && value != null && !value.trim().isEmpty()) {
                tagId = value.trim();
            }
        }
    }
}
