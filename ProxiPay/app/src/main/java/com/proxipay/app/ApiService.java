package com.proxipay.app;

import java.util.List;

import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.DELETE;
import retrofit2.http.GET;
import retrofit2.http.PATCH;
import retrofit2.http.POST;
import retrofit2.http.PUT;
import retrofit2.http.Path;
import retrofit2.http.Query;

public interface ApiService {

    @POST("api/auth/register")
    Call<ApiModels.AuthResponse> register(@Body ApiModels.RegisterRequest body);

    @POST("api/auth/login")
    Call<ApiModels.AuthResponse> login(@Body ApiModels.LoginRequest body);

    @GET("api/wallet")
    Call<ApiModels.Wallet> wallet();

    @POST("api/wallet/add-money")
    Call<ApiModels.TopUpResponse> addMoney(@Body ApiModels.AddMoneyRequest body);

    @GET("api/wallet/transactions")
    Call<ApiModels.PageResponse<ApiModels.Transaction>> transactions(@Query("size") int size);

    @GET("api/wallet/controls")
    Call<ApiModels.CardControlsResponse> controls();

    @POST("api/topup/create")
    Call<ApiModels.TopUpCreateResponse> topUpCreate(@Body ApiModels.TopUpCreateRequest body);

    @POST("api/topup/confirm")
    Call<ApiModels.TopUpConfirmResponse> topUpConfirm(@Body ApiModels.TopUpConfirmRequest body);

    @PUT("api/wallet/controls")
    Call<ApiModels.CardControlsResponse> updateControls(@Body ApiModels.CardControlsRequest body);

    @POST("api/payments/tap-tokens")
    Call<ApiModels.TapTokenResponse> createTapToken(@Body ApiModels.CreateTapTokenRequest body);

    /** Debits the signed-in customer's wallet for a Gooption NFC card/tag payment. */
    @POST("api/payments/gooption")
    Call<ApiModels.GooptionPayResponse> payWithGooption(@Body ApiModels.GooptionPayRequest body);

    /** Registered NFC cards owned by the authenticated customer (newest first). */
    @GET("api/cards")
    Call<List<ApiModels.RegisteredCard>> cards();

    /** Link an NFC card/tag scanned by the phone to the signed-in customer. */
    @POST("api/cards/link")
    Call<ApiModels.RegisteredCard> linkCard(@Body ApiModels.LinkCardRequest body);

    /** Move a card linked to another account to the signed-in customer (confirmed by the user). */
    @POST("api/cards/claim")
    Call<ApiModels.RegisteredCard> claimCard(@Body ApiModels.LinkCardRequest body);

    /** Enable/disable or rename one of the customer's registered cards. */
    @PATCH("api/cards/{cardId}")
    Call<ApiModels.RegisteredCard> updateCard(@Path("cardId") String cardId,
                                              @Body ApiModels.UpdateCardRequest body);

    /** 204 No Content on success; the body is intentionally ignored. */
    @DELETE("api/cards/{cardId}")
    Call<Void> deleteCard(@Path("cardId") String cardId);
}
