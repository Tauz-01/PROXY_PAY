package com.proxipay.backend.service;

import com.proxipay.backend.dto.TopUpConfirmRequest;
import com.proxipay.backend.dto.TopUpConfirmResponse;
import com.proxipay.backend.dto.TopUpCreateRequest;
import com.proxipay.backend.dto.TopUpCreateResponse;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

@Service
public class TopUpService {

    private final WalletRepository walletRepository;
    private final WalletTransactionRepository transactionRepository;

    @Value("${proxipay.upi.receiver-id:merchant@ybl}")
    private String receiverUpiId;

    @Value("${proxipay.upi.receiver-name:ProxiPay Merchant}")
    private String receiverName;

    public TopUpService(
            WalletRepository walletRepository,
            WalletTransactionRepository transactionRepository
    ) {
        this.walletRepository = walletRepository;
        this.transactionRepository = transactionRepository;
    }

    @Transactional
    public TopUpCreateResponse create(UUID userId, TopUpCreateRequest request) {
        Wallet wallet = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for this account"));

        PaymentProvider provider = PaymentProvider.fromApiValue(request.provider());
        if (provider == null || !provider.isTopUpProvider()) {
            provider = PaymentProvider.PHONEPE;
        }

        String txnId = "TOPUP-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();

        WalletTransaction transaction = new WalletTransaction(
                wallet,
                TransactionType.ADD_MONEY,
                provider,
                request.amount(),
                wallet.getBalance(),
                TransactionStatus.PENDING,
                txnId,
                txnId
        );

        transactionRepository.save(transaction);

        String encodedName = URLEncoder.encode(receiverName, StandardCharsets.UTF_8);
        String encodedNote = URLEncoder.encode("ProxiPay Wallet TopUp", StandardCharsets.UTF_8);

        String upiUrl = String.format(
                "upi://pay?pa=%s&pn=%s&am=%.2f&cu=INR&tr=%s&tn=%s",
                receiverUpiId,
                encodedName,
                request.amount(),
                txnId,
                encodedNote
        );

        return new TopUpCreateResponse(
                txnId,
                request.amount(),
                TransactionStatus.PENDING.name(),
                receiverUpiId,
                receiverName,
                upiUrl
        );
    }

    @Transactional
    public TopUpConfirmResponse confirm(UUID userId, TopUpConfirmRequest request) {
        Wallet wallet = walletRepository.findByUserIdForUpdate(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for this account"));

        String txnId = request.txnId().trim();

        Optional<WalletTransaction> optTxn = transactionRepository.findByWalletIdAndIdempotencyKey(wallet.getId(), txnId);
        if (optTxn.isEmpty()) {
            throw new ResourceNotFoundException("Top-up transaction not found: " + txnId);
        }

        WalletTransaction transaction = optTxn.get();

        // Idempotency check: if transaction is already completed/success, return duplicate response without double-crediting
        if (transaction.getStatus() == TransactionStatus.SUCCESS) {
            return new TopUpConfirmResponse(
                    "SUCCESS",
                    "Top-up already completed",
                    txnId,
                    transaction.getAmount(),
                    wallet.getBalance(),
                    true
            );
        }

        if (transaction.getStatus() != TransactionStatus.PENDING) {
            throw new ConflictException("Transaction is no longer pending: status is " + transaction.getStatus());
        }

        boolean isSuccess = "SUCCESS".equalsIgnoreCase(request.status());

        if (isSuccess) {
            wallet.credit(transaction.getAmount());
            transaction.setStatus(TransactionStatus.SUCCESS);
            transaction.setBalanceAfter(wallet.getBalance());

            transactionRepository.save(transaction);
            walletRepository.saveAndFlush(wallet);

            return new TopUpConfirmResponse(
                    "SUCCESS",
                    "Top-up completed successfully",
                    txnId,
                    transaction.getAmount(),
                    wallet.getBalance(),
                    false
            );
        } else {
            transaction.setStatus(TransactionStatus.FAILED);
            transactionRepository.saveAndFlush(transaction);

            return new TopUpConfirmResponse(
                    "FAILED",
                    "Top-up failed or was cancelled by user",
                    txnId,
                    transaction.getAmount(),
                    wallet.getBalance(),
                    false
            );
        }
    }
}
