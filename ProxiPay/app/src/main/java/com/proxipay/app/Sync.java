package com.proxipay.app;

import android.content.Context;

import com.google.gson.Gson;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import retrofit2.Response;

/**
 * Bridges the local Store cache with the ProxiPay backend. All network calls run
 * on a background thread; callbacks are delivered on the main thread.
 */
public final class Sync {

    public interface Callback {
        void onResult(boolean online, String error);
    }

    private static final Gson GSON = new Gson();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    private Sync() {
    }

    public static void io(Runnable task) {
        IO.execute(task);
    }

    /** Saves the token, user and wallet from a register/login response. */
    public static void applyAuth(Context context, ApiModels.AuthResponse auth) {
        Store.setToken(context, auth.token);
        if (auth.user != null) {
            Store.saveUser(context, auth.user.name, auth.user.phone,
                    auth.user.age == null ? 0 : auth.user.age);
        }
        if (auth.wallet != null) {
            Store.setWallet(context, Math.round(auth.wallet.balance),
                    auth.wallet.blocked, Math.round(auth.wallet.dailyLimit));
        }
        Store.setSpentToday(context, 0);
    }

    /** Fetches wallet, controls and transaction history and updates the local cache. */
    public static void refresh(Context context, Callback callback) {
        final Context app = context.getApplicationContext();
        IO.execute(() -> {
            try {
                ApiService api = Api.service(app);

                Response<ApiModels.Wallet> walletResponse = api.wallet().execute();
                if (!walletResponse.isSuccessful() || walletResponse.body() == null) {
                    fail(callback, httpError(walletResponse));
                    return;
                }

                Response<ApiModels.PageResponse<ApiModels.Transaction>> txResponse =
                        api.transactions(50).execute();
                if (!txResponse.isSuccessful() || txResponse.body() == null) {
                    fail(callback, httpError(txResponse));
                    return;
                }

                Response<ApiModels.CardControlsResponse> controlsResponse = api.controls().execute();
                if (!controlsResponse.isSuccessful() || controlsResponse.body() == null) {
                    fail(callback, httpError(controlsResponse));
                    return;
                }

                ApiModels.Wallet wallet = walletResponse.body();
                ApiModels.CardControlsResponse controls = controlsResponse.body();
                Store.setWallet(app, Math.round(wallet.balance),
                        wallet.blocked, Math.round(wallet.dailyLimit));
                Store.setSpentToday(app, Math.round(controls.spentToday));

                List<Store.Txn> txns = new ArrayList<>();
                if (txResponse.body().items != null) {
                    for (ApiModels.Transaction t : txResponse.body().items) {
                        Store.Txn item = new Store.Txn();
                        item.type = t.type;
                        item.title = t.title == null ? "" : t.title;
                        item.sub = t.sub == null ? "" : t.sub;
                        item.amount = Math.round(t.amount);
                        item.time = t.time > 0 ? t.time : System.currentTimeMillis();
                        txns.add(item);
                    }
                }
                Store.saveTxns(app, txns);

                notifyResult(callback, true, null);
            } catch (Exception e) {
                fail(callback, friendly(e, app));
            }
        });
    }

    /** Pushes block/daily-limit changes to the backend. Either field may be null. */
    public static void pushControls(Context context, Boolean blocked, Double dailyLimit,
                                    Callback callback) {
        final Context app = context.getApplicationContext();
        IO.execute(() -> {
            try {
                ApiModels.CardControlsRequest request = new ApiModels.CardControlsRequest();
                request.blocked = blocked;
                request.dailyLimit = dailyLimit;
                Response<ApiModels.CardControlsResponse> response =
                        Api.service(app).updateControls(request).execute();
                if (!response.isSuccessful() || response.body() == null) {
                    fail(callback, httpError(response));
                    return;
                }
                ApiModels.CardControlsResponse controls = response.body();
                Store.setWallet(app, Store.getBalance(app), controls.blocked,
                        Math.round(controls.dailyLimit));
                Store.setSpentToday(app, Math.round(controls.spentToday));
                notifyResult(callback, true, null);
            } catch (Exception e) {
                fail(callback, friendly(e, app));
            }
        });
    }

    private static void notifyResult(Callback callback, boolean online, String error) {
        Api.onMain(() -> {
            if (callback != null) callback.onResult(online, error);
        });
    }

    private static void fail(Callback callback, String error) {
        notifyResult(callback, false, error);
    }

    public static String parseError(Response<?> response) {
        try {
            if (response.errorBody() != null) {
                ApiModels.ApiError error =
                        GSON.fromJson(response.errorBody().string(), ApiModels.ApiError.class);
                if (error != null && error.message != null && !error.message.isEmpty()) {
                    return error.message;
                }
            }
        } catch (Exception ignored) {
        }
        return "Server error (" + response.code() + ")";
    }

    public static String httpError(Response<?> response) {
        if (response.code() == 401) {
            return "Session expired or invalid credentials. Sign up again.";
        }
        return parseError(response);
    }

    public static String friendly(Exception e, Context context) {
        if (e instanceof IOException) {
            return "Cannot reach backend at " + Store.getBackendUrl(context);
        }
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
