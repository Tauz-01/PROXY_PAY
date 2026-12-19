package com.proxipay.app;

import java.util.List;

/** JSON request/response bodies for the ProxiPay Spring Boot backend. */
public final class ApiModels {

    private ApiModels() {
    }

    public static class RegisterRequest {
        public String name;
        public String phone;
        public Integer age;
        public String password;
    }

    public static class LoginRequest {
        public String phone;
        public String password;
    }

    public static class AuthResponse {
        public String token;
        public String tokenType;
        public long expiresIn;
        public User user;
        public Wallet wallet;
    }

    public static class User {
        public String id;
        public String name;
        public String phone;
        public Integer age;
        public String cardNumber;
    }

    public static class Wallet {
        public String id;
        public double balance;
        public String currency;
        public boolean blocked;
        public double dailyLimit;
    }

    public static class AddMoneyRequest {
        public double amount;
        public String provider;
        public String clientRequestId;
    }

    public static class TopUpResponse {
        public String transactionId;
        public String referenceId;
        public String status;
        public boolean duplicate;
        public double amount;
        public String provider;
        public double balance;
    }

    public static class PageResponse<T> {
        public List<T> items;
        public int page;
        public int size;
        public long totalItems;
        public int totalPages;
    }

    public static class Transaction {
        public String id;
        public String type;
        public String title;
        public String sub;
        public double amount;
        public String provider;
        public String providerDisplayName;
        public String status;
        public Double balanceAfter;
        public long time;
        public String terminalName;
        public String paymentReference;
    }

    public static class CardControlsRequest {
        public Boolean blocked;
        public Double dailyLimit;
    }

    public static class CardControlsResponse {
        public boolean blocked;
        public double dailyLimit;
        public double spentToday;
        public double remainingToday;
    }

    public static class TopUpCreateRequest {
        public double amount;
        public String provider;
    }

    public static class TopUpCreateResponse {
        public String txnId;
        public double amount;
        public String status;
        public String receiverUpiId;
        public String receiverName;
        public String upiUrl;
    }

    public static class TopUpConfirmRequest {
        public String txnId;
        public String status;
    }

    public static class TopUpConfirmResponse {
        public String status;
        public String message;
        public String txnId;
        public double amount;
        public double balance;
        public boolean duplicate;
    }

    public static class CreateTapTokenRequest {
        public double maxAmount;
        public Integer ttlSeconds;
        public String terminalId;
        /** Keeps the token out of the terminal's pending poll until the phone sends it. */
        public Boolean offline;
    }

    public static class TapTokenResponse {
        public String token;
        public String tokenType;
        public String expiresAt;
        public long expiresInSeconds;
        public double maxAmount;
        public String terminalId;
    }

    /** NFC card registered to the customer by a ProxiPay terminal. */
    public static class RegisteredCard {
        public String id;
        public String uid;
        public String label;
        public Boolean active;
        public String createdAt;
        public String updatedAt;
        public String lastUsedAt;
        public Boolean alreadyRegistered;
    }

    /** POST /api/cards/link: link a card/tag UID read by the phone to this account. */
    public static class LinkCardRequest {
        public String uid;
        public String label;

        public LinkCardRequest(String uid, String label) {
            this.uid = uid;
            this.label = label;
        }
    }

    /** PATCH /api/cards/{cardId}: send only the field(s) being changed. */
    public static class UpdateCardRequest {
        public Boolean active;
        public String label;

        public UpdateCardRequest() {
        }

        public UpdateCardRequest(Boolean active, String label) {
            this.active = active;
            this.label = label;
        }
    }

    /** POST /api/payments/gooption: direct wallet payment from a tapped NFC tag/card. */
    public static class GooptionPayRequest {
        public String merchant;
        public double amount;
        public String tagId;
        public String clientRequestId;
    }

    public static class GooptionPayResponse {
        public String status;
        public String message;
        public boolean duplicate;
        public String transactionId;
        public String referenceId;
        public String merchant;
        public String tagId;
        public double amount;
        public double balance;
    }

    public static class ApiError {
        public int status;
        public String error;
        public String message;
        public java.util.Map<String, String> fieldErrors;
    }
}
