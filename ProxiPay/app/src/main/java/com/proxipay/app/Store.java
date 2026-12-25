package com.proxipay.app;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Type;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Local storage for the demo (SharedPreferences).
 * Later you can replace these methods with calls to your Spring Boot backend.
 */
public class Store {
    private static final String PREFS = "proxipay";

    public static class Txn {
        public String type;   // "ADD" or "PAY"
        public String title;
        public String sub;
        public long amount;
        public long time;
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------- user ----------
    public static boolean isLoggedIn(Context c) {
        return sp(c).getBoolean("logged_in", false);
    }

    public static void saveUser(Context c, String name, String phone, int age) {
        sp(c).edit().putBoolean("logged_in", true).putString("name", name)
                .putString("phone", phone).putInt("age", age).apply();
    }

    public static void logout(Context c) {
        sp(c).edit().clear().apply();
    }

    // ---------- backend session ----------
    /** Default local backend for the current dev LAN (PC 192.168.1.22, H2 profile on 8080). */
    public static final String DEFAULT_BACKEND_URL = "http://192.168.1.22:8080/";

    public static String getToken(Context c) {
        return sp(c).getString("token", "");
    }

    public static void setToken(Context c, String token) {
        sp(c).edit().putString("token", token == null ? "" : token).apply();
    }

    public static String getBackendUrl(Context c) {
        return normalizeUrl(sp(c).getString("backend_url", DEFAULT_BACKEND_URL));
    }

    /**
     * Stores the backend URL. When the URL actually changes, every cached
     * artifact from the previous server (JWT, user, wallet/balance, controls,
     * transactions) is wiped so stale data can never be shown or sent to the
     * new server. Saving the same URL keeps the offline cache intact.
     *
     * @return true when the backend changed and the local session/cache was cleared
     */
    public static boolean setBackendUrl(Context c, String url) {
        String normalized = normalizeUrl(url);
        String current = getBackendUrl(c);
        if (normalized.equals(current)) {
            // Same backend: keep session and offline cache untouched.
            sp(c).edit().putString("backend_url", normalized).apply();
            return false;
        }
        sp(c).edit().clear().putString("backend_url", normalized).apply();
        return true;
    }

    public static String normalizeUrl(String raw) {
        String url = raw == null ? "" : raw.trim();
        if (url.isEmpty()) return DEFAULT_BACKEND_URL;
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "http://" + url;
        }
        if (!url.endsWith("/")) url = url + "/";
        return url;
    }

    public static String getName(Context c) {
        return sp(c).getString("name", "Guest");
    }

    public static String getPhone(Context c) {
        return sp(c).getString("phone", "");
    }

    public static int getAge(Context c) {
        return sp(c).getInt("age", 0);
    }

    /** Demo card number built from the phone number, e.g. 5332 9876 5432 3210. */
    public static String cardNumber(Context c) {
        String p = getPhone(c);
        while (p.length() < 10) p = p + "0";
        return "5332 " + p.substring(0, 4) + " " + p.substring(4, 8) + " " + p.substring(6, 10);
    }

    // ---------- wallet ----------
    public static long getBalance(Context c) {
        return sp(c).getLong("balance", 0L);
    }

    public static void setBalance(Context c, long balance) {
        sp(c).edit().putLong("balance", balance).apply();
    }

    /** Applies wallet state returned by the backend. */
    public static void setWallet(Context c, long balance, boolean blocked, long dailyLimit) {
        sp(c).edit()
                .putLong("balance", balance)
                .putBoolean("blocked", blocked)
                .putLong("daily_limit", dailyLimit)
                .apply();
    }

    public static void setSpentToday(Context c, long spent) {
        sp(c).edit()
                .putString("spent_day", today())
                .putLong("spent_amt", spent)
                .apply();
    }

    public static void addMoney(Context c, long amount, String method) {
        sp(c).edit().putLong("balance", getBalance(c) + amount).apply();
        addTxn(c, "ADD", "Money Added", "via " + method, amount);
    }

    /** Returns null when the payment worked, otherwise a short error message. */
    public static String pay(Context c, long amount, String merchant) {
        if (isBlocked(c)) return "Your card is blocked";
        if (amount <= 0) return "Invalid amount";
        if (amount > getBalance(c)) return "Insufficient balance";
        if (spentToday(c) + amount > getDailyLimit(c)) return "Daily limit reached";
        sp(c).edit().putLong("balance", getBalance(c) - amount)
                .putString("spent_day", today())
                .putLong("spent_amt", spentToday(c) + amount).apply();
        addTxn(c, "PAY", "Payment to Merchant", merchant, amount);
        return null;
    }

    private static String today() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }

    public static long spentToday(Context c) {
        return today().equals(sp(c).getString("spent_day", "")) ? sp(c).getLong("spent_amt", 0L) : 0L;
    }

    public static boolean isBlocked(Context c) {
        return sp(c).getBoolean("blocked", false);
    }

    public static void setBlocked(Context c, boolean blocked) {
        sp(c).edit().putBoolean("blocked", blocked).apply();
    }

    public static long getDailyLimit(Context c) {
        return sp(c).getLong("daily_limit", 500L);
    }

    public static void setDailyLimit(Context c, long limit) {
        sp(c).edit().putLong("daily_limit", limit).apply();
    }

    // ---------- NFC payment security ----------
    /**
     * When true (the default), an NFC card payment asks for fingerprint / screen
     * lock first. When false, the payment is sent immediately after the card is
     * tapped. This only gates the local confirmation prompt: the backend still
     * enforces the JWT session, card block, daily limit and balance.
     */
    public static boolean isSecurityEnabled(Context c) {
        return sp(c).getBoolean("nfc_security", true);
    }

    public static void setSecurityEnabled(Context c, boolean enabled) {
        sp(c).edit().putBoolean("nfc_security", enabled).apply();
    }

    // ---------- history ----------
    private static void addTxn(Context c, String type, String title, String sub, long amount) {
        try {
            JSONArray old = new JSONArray(sp(c).getString("txns", "[]"));
            JSONArray fresh = new JSONArray();
            JSONObject o = new JSONObject();
            o.put("type", type);
            o.put("title", title);
            o.put("sub", sub);
            o.put("amount", amount);
            o.put("time", System.currentTimeMillis());
            fresh.put(o);
            for (int i = 0; i < old.length() && i < 99; i++) {
                fresh.put(old.get(i));
            }
            sp(c).edit().putString("txns", fresh.toString()).apply();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /** Replaces the cached history with the list fetched from the backend. */
    public static void saveTxns(Context c, List<Txn> txns) {
        try {
            JSONArray arr = new JSONArray();
            for (Txn t : txns) {
                JSONObject o = new JSONObject();
                o.put("type", t.type);
                o.put("title", t.title);
                o.put("sub", t.sub);
                o.put("amount", t.amount);
                o.put("time", t.time);
                arr.put(o);
            }
            sp(c).edit().putString("txns", arr.toString()).apply();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static List<Txn> getTxns(Context c) {
        List<Txn> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(sp(c).getString("txns", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Txn t = new Txn();
                t.type = o.getString("type");
                t.title = o.getString("title");
                t.sub = o.optString("sub", "");
                t.amount = o.getLong("amount");
                t.time = o.getLong("time");
                list.add(t);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    // ---------- registered NFC cards (offline cache) ----------
    private static final Gson GSON = new Gson();
    private static final Type CARD_LIST_TYPE =
            new TypeToken<List<ApiModels.RegisteredCard>>() { }.getType();

    /** Replaces the cached registered-card list with the latest backend response. */
    public static void saveCards(Context c, List<ApiModels.RegisteredCard> cards) {
        try {
            sp(c).edit().putString("cards",
                    GSON.toJson(cards == null ? new ArrayList<ApiModels.RegisteredCard>() : cards)).apply();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /** Last known registered cards; empty when nothing was cached or cache is corrupt. */
    public static List<ApiModels.RegisteredCard> getCards(Context c) {
        try {
            String raw = sp(c).getString("cards", "");
            if (raw.isEmpty()) return new ArrayList<>();
            List<ApiModels.RegisteredCard> list = GSON.fromJson(raw, CARD_LIST_TYPE);
            return list == null ? new ArrayList<>() : list;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    // ---------- formatting ----------
    public static String rupees(long v) {
        return "\u20B9" + String.format(Locale.US, "%,d", v);
    }

    public static String rupeesWithPaise(double v) {
        return "\u20B9" + String.format(Locale.US, "%,.2f", v);
    }

    /** Whole-rupee cached wallet balance formatted with paise, e.g. \u20B9500.00. */
    public static String rupeesWithStoredPaise(Context c) {
        return rupeesWithPaise(getBalance(c));
    }
}
