package com.proxipay.backend.service;

import com.proxipay.backend.dto.CardControlsRequest;
import com.proxipay.backend.dto.CardControlsResponse;
import com.proxipay.backend.entity.TransactionStatus;
import com.proxipay.backend.entity.TransactionType;
import com.proxipay.backend.entity.Wallet;
import com.proxipay.backend.exception.BadRequestException;
import com.proxipay.backend.exception.ResourceNotFoundException;
import com.proxipay.backend.repository.WalletRepository;
import com.proxipay.backend.repository.WalletTransactionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

@Service
public class CardControlsService {

    private static final List<BigDecimal> ALLOWED_DAILY_LIMITS = List.of(
            new BigDecimal("100.00"),
            new BigDecimal("500.00"),
            new BigDecimal("1000.00"),
            new BigDecimal("2000.00")
    );

    private final WalletRepository walletRepository;
    private final WalletTransactionRepository transactionRepository;
    private final ZoneId zoneId;

    public CardControlsService(
            WalletRepository walletRepository,
            WalletTransactionRepository transactionRepository,
            @Value("${app.wallet.time-zone:Asia/Kolkata}") String timeZone
    ) {
        this.walletRepository = walletRepository;
        this.transactionRepository = transactionRepository;
        this.zoneId = ZoneId.of(timeZone);
    }

    @Transactional(readOnly = true)
    public CardControlsResponse getControls(UUID userId) {
        Wallet wallet = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for this account"));
        return response(wallet);
    }

    @Transactional
    public CardControlsResponse updateControls(UUID userId, CardControlsRequest request) {
        if (request.blocked() == null && request.dailyLimit() == null) {
            throw new BadRequestException("Provide at least one control to update (blocked or dailyLimit)");
        }

        Wallet wallet = walletRepository.findByUserIdForUpdate(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for this account"));

        if (request.dailyLimit() != null) {
            BigDecimal limit = request.dailyLimit().setScale(2, RoundingMode.HALF_UP);
            boolean allowed = ALLOWED_DAILY_LIMITS.stream()
                    .anyMatch(value -> value.compareTo(limit) == 0);
            if (!allowed) {
                throw new BadRequestException(
                        "Daily limit must be one of 100.00, 500.00, 1000.00 or 2000.00"
                );
            }
            wallet.setDailyLimit(limit);
        }
        if (request.blocked() != null) {
            wallet.setBlocked(request.blocked());
        }

        walletRepository.saveAndFlush(wallet);
        return response(wallet);
    }

    /**
     * Sum of successful PAYMENT transactions for the wallet's current local day.
     * Must be called inside a transaction; terminal payment calls it while the
     * wallet row is locked.
     */
    @Transactional(readOnly = true)
    public BigDecimal spentToday(Wallet wallet) {
        LocalDate today = LocalDate.now(zoneId);
        Instant start = today.atStartOfDay(zoneId).toInstant();
        Instant end = today.plusDays(1).atStartOfDay(zoneId).toInstant();

        BigDecimal spent = transactionRepository.sumAmountBetween(
                wallet.getId(),
                TransactionType.PAYMENT,
                TransactionStatus.SUCCESS,
                start,
                end
        );
        return spent == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY)
                : spent.setScale(2, RoundingMode.HALF_UP);
    }

    public CardControlsResponse response(Wallet wallet) {
        BigDecimal spentToday = spentToday(wallet);
        BigDecimal remaining = wallet.getDailyLimit().subtract(spentToday);
        if (remaining.signum() < 0) {
            remaining = BigDecimal.ZERO.setScale(2, RoundingMode.UNNECESSARY);
        }
        return new CardControlsResponse(
                wallet.isBlocked(),
                wallet.getDailyLimit().setScale(2, RoundingMode.HALF_UP),
                spentToday,
                remaining.setScale(2, RoundingMode.HALF_UP)
        );
    }
}
