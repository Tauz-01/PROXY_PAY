package com.proxipay.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

/** Builds a Retrofit client for the backend URL stored in the app settings. */
public final class Api {

    private static final Map<String, ApiService> CACHE = new HashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private Api() {
    }

    public static ApiService service(Context context) {
        final Context app = context.getApplicationContext();
        final String baseUrl = Store.getBackendUrl(app);
        synchronized (CACHE) {
            ApiService cached = CACHE.get(baseUrl);
            if (cached != null) return cached;

            OkHttpClient client = new OkHttpClient.Builder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .writeTimeout(20, TimeUnit.SECONDS)
                    .addInterceptor(chain -> {
                        Request.Builder builder = chain.request().newBuilder()
                                .header("Accept", "application/json");
                        String token = Store.getToken(app);
                        if (token != null && !token.isEmpty()) {
                            builder.header("Authorization", "Bearer " + token);
                        }
                        return chain.proceed(builder.build());
                    })
                    .build();

            Retrofit retrofit = new Retrofit.Builder()
                    .baseUrl(baseUrl)
                    .client(client)
                    .addConverterFactory(GsonConverterFactory.create())
                    .build();
            ApiService service = retrofit.create(ApiService.class);
            CACHE.put(baseUrl, service);
            return service;
        }
    }

    public static void onMain(Runnable action) {
        MAIN.post(action);
    }
}
