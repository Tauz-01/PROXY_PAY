package com.proxipay.backend.service;

import com.proxipay.backend.dto.TopUpResponse;
import com.proxipay.backend.dto.TransactionResponse;
import com.proxipay.backend.dto.UserResponse;
import com.proxipay.backend.dto.WalletResponse;
import com.proxipay.backend.entity.TransactionType;
import com.proxipay.backend.entity.User;
import com.proxipay.backend.entity.Wallet;
import com.proxipay.backend.entity.WalletTransaction;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class ApiMapper {

    private ApiMapper() {
    }

    public static UserResponse toUserResponse(User user) {
        return new UserResponse(
                user.getId(),
                user.getName(),
                user.getPhone(),
                user.getAge(),
                cardNumber(user.getPhone()),
                user.getCreatedAt()
        );
    }

    public static WalletResponse toWalletResponse(Wallet wallet) {
        return new WalletResponse(
                wallet.getId(),
                wallet.getBalance().setScale(2, RoundingMode.HALF_UP),
                wallet.getCurrency(),
                wallet.isBlocked(),
                wallet.getDailyLimit().setScale(2, RoundingMode.HALF_UP),
                wallet.getCreatedAt(),
                wallet.getUpdatedAt()
        );
    }

    public static TransactionResponse toTransactionResponse(WalletTransaction transaction) {
        String title = transaction.getType() == TransactionType.ADD_MONEY
                ? "Money Added"
                : "Payment to Merchant";
        String sub;
        if (transaction.getType() == TransactionType.ADD_MONEY) {
            sub = "via " + transaction.getProvider().getDisplayName();
        } else if (transaction.getTerminalName() != null) {
            sub = transaction.getTerminalName();
        } else {
            sub = transaction.getProvider().getDisplayName();
        }

        return new TransactionResponse(
                transaction.getId(),
                transaction.getReferenceId(),
                transaction.getType().getApiValue(),
                title,
                sub,
                transaction.getAmount().setScale(2, RoundingMode.HALF_UP),
                transaction.getProvider().name(),
                transaction.getProvider().getDisplayName(),
                transaction.getStatus().name(),
                transaction.getBalanceAfter().setScale(2, RoundingMode.HALF_UP),
                transaction.getCreatedAt().toEpochMilli(),
                transaction.getCreatedAt(),
                transaction.getTerminalId(),
                transaction.getTerminalName(),
                transaction.getTerminalReference()
        );
    }

    public static TopUpResponse toTopUpResponse(
            WalletTransaction transaction,
            BigDecimal currentBalance,
            boolean duplicate
    ) {
        return new TopUpResponse(
                transaction.getId(),
                transaction.getReferenceId(),
                transaction.getStatus().name(),
                duplicate,
                transaction.getAmount().setScale(2, RoundingMode.HALF_UP),
                transaction.getProvider(),
                transaction.getProvider().getDisplayName(),
                currentBalance.setScale(2, RoundingMode.HALF_UP),
                transaction.getCreatedAt(),
                toTransactionResponse(transaction)
        );
    }

    /**
     * Mirrors Store.cardNumber() in the Android app: 5332 + segments of the phone.
     */
    private static String cardNumber(String phone) {
        String p = phone == null ? "" : phone;
        while (p.length() < 10) {
            p = p + "0";
        }
        if (p.length() > 10) {
            p = p.substring(0, 10);
        }
        return "5332 " + p.substring(0, 4) + " " + p.substring(4, 8) + " " + p.substring(6, 10);
    }
}
