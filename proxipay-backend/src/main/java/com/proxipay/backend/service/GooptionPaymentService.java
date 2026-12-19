package com.proxipay.backend.service;

import com.proxipay.backend.dto.GooptionPaymentRequest;
import com.proxipay.backend.dto.GooptionPaymentResponse;
import com.proxipay.backend.entity.PaymentProvider;
import com.proxipay.backend.entity.TransactionStatus;
import com.proxipay.backend.entity.TransactionType;
import com.proxipay.backend.entity.Wallet;
import com.proxipay.backend.entity.WalletTransaction;
import com.proxipay.backend.exception.BadRequestException;
import com.proxipay.backend.exception.ConflictException;
import com.proxipay.backend.exception.ResourceNotFoundException;
import com.proxipay.backend.repository.WalletRepository;
import com.proxipay.backend.repository.WalletTransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Customer-initiated wallet payment from a Gooption NFC card/tag. The wallet
 * row is locked first so the idempotency check, balance checks, debit and
 * transaction insert all happen in one database transaction. Card controls
 * (blocked flag and daily limit) apply exactly as they do for terminal taps.
 */
@Service
public class GooptionPaymentService {

    private static final BigDecimal MIN_PAYMENT = new BigDecimal("1.00");
    private static final BigDecimal MAX_PAYMENT = new BigDecimal("10000.00");

    private final WalletRepository walletRepository;
    private final WalletTransactionRepository transactionRepository;
    private final CardControlsService cardControlsService;

    public GooptionPaymentService(
            WalletRepository walletRepository,
            WalletTransactionRepository transactionRepository,
            CardControlsService cardControlsService
    ) {
        this.walletRepository = walletRepository;
        this.transactionRepository = transactionRepository;
        this.cardControlsService = cardControlsService;
    }

    @Transactional
    public GooptionPaymentResponse pay(UUID userId, GooptionPaymentRequest request) {
        BigDecimal amount = validateAmount(request.amount());
        String merchant = request.merchant().trim();
        if (merchant.isEmpty()) {
            throw new BadRequestException("Merchant name is required");
        }
        String tagId = request.tagId() == null || request.tagId().trim().isEmpty()
                ? null
                : request.tagId().trim();
        String idempotencyKey = request.clientRequestId().trim();

        Wallet wallet = walletRepository.findByUserIdForUpdate(userId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Wallet not found for this account. Call POST /api/wallet to create it."
                ));

        Optional<WalletTransaction> existing = transactionRepository
                .findByWalletIdAndIdempotencyKey(wallet.getId(), idempotencyKey);
        if (existing.isPresent()) {
            WalletTransaction transaction = existing.get();
            if (transaction.getType() != TransactionType.PAYMENT
                    || transaction.getAmount().compareTo(amount) != 0
                    || !merchant.equals(transaction.getTerminalName())) {
                throw new ConflictException(
                        "This clientRequestId was already used with different payment details"
                );
            }
            return toResponse(transaction, wallet.getBalance(), true, tagId);
        }

        if (wallet.isBlocked()) {
            throw new ConflictException("Your card is blocked. Unblock it to make payments.");
        }

        BigDecimal spentToday = cardControlsService.spentToday(wallet);
        if (spentToday.add(amount).compareTo(wallet.getDailyLimit()) > 0) {
            throw new ConflictException("Daily spending limit reached");
        }
        if (wallet.getBalance().compareTo(amount) < 0) {
            throw new ConflictException("Insufficient wallet balance");
        }

        wallet.debit(amount);

        WalletTransaction transaction = new WalletTransaction(
                wallet,
                TransactionType.PAYMENT,
                PaymentProvider.GOOPTION_TAG,
                amount,
                wallet.getBalance(),
                TransactionStatus.SUCCESS,
                newReferenceId(),
                idempotencyKey,
                null,
                merchant,
                null
        );
        transaction = transactionRepository.save(transaction);
        walletRepository.saveAndFlush(wallet);

        return toResponse(transaction, wallet.getBalance(), false, tagId);
    }

    private GooptionPaymentResponse toResponse(
            WalletTransaction transaction,
            BigDecimal balance,
            boolean duplicate,
            String tagId
    ) {
        return new GooptionPaymentResponse(
                "SUCCESS",
                duplicate
                        ? "Payment was already processed; no money was deducted again"
                        : "Payment successful",
                duplicate,
                transaction.getId(),
                transaction.getReferenceId(),
                transaction.getTerminalName(),
                tagId,
                transaction.getAmount().setScale(2, RoundingMode.HALF_UP),
                balance.setScale(2, RoundingMode.HALF_UP),
                ApiMapper.toTransactionResponse(transaction)
        );
    }

    private BigDecimal validateAmount(BigDecimal rawAmount) {
        if (rawAmount == null) {
            throw new BadRequestException("Amount is required");
        }
        if (rawAmount.compareTo(MIN_PAYMENT) < 0) {
            throw new BadRequestException("Minimum payment amount is 1.00");
        }
        if (rawAmount.compareTo(MAX_PAYMENT) > 0) {
            throw new BadRequestException("Maximum payment amount is 10000.00");
        }
        return rawAmount.setScale(2, RoundingMode.HALF_UP);
    }

    private String newReferenceId() {
        String random = UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
        return "TXN-" + random.substring(0, 24);
    }
}
