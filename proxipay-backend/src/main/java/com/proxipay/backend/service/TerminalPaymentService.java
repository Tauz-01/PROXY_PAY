package com.proxipay.backend.service;

import com.proxipay.backend.dto.PendingTapTokenResponse;
import com.proxipay.backend.dto.TerminalPaymentRequest;
import com.proxipay.backend.dto.TerminalPaymentResponse;
import com.proxipay.backend.entity.NfcCard;
import com.proxipay.backend.entity.PaymentAuthorization;
import com.proxipay.backend.entity.PaymentStatus;
import com.proxipay.backend.entity.PaymentProvider;
import com.proxipay.backend.entity.Terminal;
import com.proxipay.backend.entity.TerminalStatus;
import com.proxipay.backend.entity.TransactionStatus;
import com.proxipay.backend.entity.TransactionType;
import com.proxipay.backend.entity.Wallet;
import com.proxipay.backend.entity.WalletTransaction;
import com.proxipay.backend.repository.PaymentAuthorizationRepository;
import com.proxipay.backend.repository.TerminalRepository;
import com.proxipay.backend.repository.WalletRepository;
import com.proxipay.backend.repository.WalletTransactionRepository;
import com.proxipay.backend.security.TerminalPrincipal;
import com.proxipay.backend.util.Hashing;
import com.proxipay.backend.util.TerminalMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class TerminalPaymentService {

    private static final Logger log = LoggerFactory.getLogger(TerminalPaymentService.class);

    private static final BigDecimal MIN_PAYMENT = new BigDecimal("1.00");
    private static final BigDecimal MAX_PAYMENT = new BigDecimal("10000.00");

    private final TerminalRepository terminalRepository;
    private final WalletRepository walletRepository;
    private final WalletTransactionRepository transactionRepository;
    private final TapTokenService tapTokenService;
    private final CardControlsService cardControlsService;
    private final NfcCardService nfcCardService;
    private final PaymentAuthorizationRepository authorizationRepository;

    public TerminalPaymentService(
            TerminalRepository terminalRepository,
            WalletRepository walletRepository,
            WalletTransactionRepository transactionRepository,
            TapTokenService tapTokenService,
            CardControlsService cardControlsService,
            NfcCardService nfcCardService,
            PaymentAuthorizationRepository authorizationRepository
    ) {
        this.terminalRepository = terminalRepository;
        this.walletRepository = walletRepository;
        this.transactionRepository = transactionRepository;
        this.tapTokenService = tapTokenService;
        this.cardControlsService = cardControlsService;
        this.nfcCardService = nfcCardService;
        this.authorizationRepository = authorizationRepository;
    }

    /**
     * Returns the newest unexpired, unused tap authorization created by the
     * phone app after fingerprint. The demo ESP32 polls this endpoint so the
     * customer only has to confirm on the phone and tap (no serial token).
     */
    @Transactional(readOnly = true)
    public Optional<PendingTapTokenResponse> latestPendingTapToken(TerminalPrincipal principal) {
        Terminal terminal = terminalRepository.findByTerminalId(principal.terminalId()).orElse(null);
        if (terminal == null || terminal.getStatus() != TerminalStatus.ACTIVE) {
            return Optional.empty();
        }
        Instant now = Instant.now();
        return authorizationRepository
                .findFirstByUsedAtIsNullAndExpiresAtAfterAndRawTokenIsNotNullOrderByCreatedAtDesc(now)
                .map(auth -> new PendingTapTokenResponse(
                        auth.getRawToken(),
                        auth.getMaxAmount(),
                        Math.max(0L, Duration.between(now, auth.getExpiresAt()).toSeconds())
                ));
    }

    /**
     * Processes one ESP32 payment request. The terminal row is locked first so
     * the duplicate-reference check, token single-use check, balance check,
     * debit and transaction insert all happen in one database transaction.
     *
     * <p>Business outcomes are returned in the body with an explicit status;
     * the ESP32 should use the JSON status rather than HTTP codes alone.</p>
     */
    @Transactional
    public TerminalPaymentResponse process(
            TerminalPrincipal principal,
            TerminalPaymentRequest request
    ) {
        String terminalId = request.terminalId().trim();
        String paymentReference = request.paymentReference().trim();

        if (!principal.terminalId().equals(terminalId)) {
            return unauthorized(
                    terminalId,
                    null,
                    "TERMINAL_MISMATCH",
                    "Request terminalId does not match the authenticated terminal",
                    request.amount(),
                    paymentReference
            );
        }

        Terminal terminal = terminalRepository.findByTerminalIdForUpdate(terminalId).orElse(null);
        if (terminal == null) {
            return unauthorized(
                    terminalId,
                    null,
                    "INVALID_TERMINAL_CREDENTIALS",
                    "Terminal is not registered",
                    request.amount(),
                    paymentReference
            );
        }
        if (terminal.getStatus() != TerminalStatus.ACTIVE) {
            return unauthorized(
                    terminal.getTerminalId(),
                    terminal.getName(),
                    "INACTIVE_TERMINAL",
                    "Terminal is inactive",
                    request.amount(),
                    paymentReference
            );
        }

        BigDecimal amount;
        try {
            amount = validateAmount(request.amount());
        } catch (IllegalArgumentException ex) {
            return failed(
                    terminal,
                    "VALIDATION_ERROR",
                    ex.getMessage(),
                    request.amount(),
                    null,
                    paymentReference
            );
        }

        Optional<WalletTransaction> duplicate = transactionRepository
                .findByTerminalIdAndTerminalReference(terminal.getTerminalId(), paymentReference);
        if (duplicate.isPresent()) {
            return duplicateResponse(terminal, duplicate.get(), amount, paymentReference);
        }

        String customerToken = request.customerToken() == null
                ? ""
                : request.customerToken().trim();

        PaymentAuthorization authorization = null;
        NfcCard registeredCard = null;
        UUID userId;

        if (!customerToken.isEmpty()) {
            // Existing, higher-assurance flow: a single-use customer tap token
            // authorizes this payment. nfcUid remains an optional audit hint,
            // but when it matches one of the customer's registered cards we use
            // that card's phone-set label as the payee name.
            try {
                authorization = tapTokenService.validateAndLock(customerToken);
            } catch (PaymentAuthorizationException ex) {
                return unauthorized(
                        terminal.getTerminalId(),
                        terminal.getName(),
                        ex.getReason(),
                        ex.getMessage(),
                        amount,
                        paymentReference
                );
            }

            if (authorization.getTerminalId() != null
                    && !authorization.getTerminalId().equals(terminal.getTerminalId())) {
                return unauthorized(
                        terminal.getTerminalId(),
                        terminal.getName(),
                        "TOKEN_TERMINAL_MISMATCH",
                        "This customer token is restricted to a different terminal",
                        amount,
                        paymentReference
                );
            }
            if (amount.compareTo(authorization.getMaxAmount()) > 0) {
                return unauthorized(
                        terminal.getTerminalId(),
                        terminal.getName(),
                        "TOKEN_AMOUNT_LIMIT",
                        "Amount exceeds the customer's authorized tap limit",
                        amount,
                        paymentReference
                );
            }

            userId = authorization.getUser().getId();

            String tappedUid = request.nfcUid() == null ? "" : request.nfcUid().trim();
            if (!tappedUid.isEmpty()) {
                try {
                    NfcCard tappedCard = nfcCardService.findForPayment(tappedUid).orElse(null);
                    if (tappedCard != null && tappedCard.getOwner().getId().equals(userId)) {
                        registeredCard = tappedCard;
                        log.info("Phone-token payment resolved registered card label='{}' uid={}",
                                registeredCard.getLabel(), tappedUid);
                    }
                } catch (IllegalArgumentException ignored) {
                    // Phone HCE / non-hex UID hints are optional audit data.
                }
            }
        } else {
            // Registered-card flow: the server resolves the customer from the
            // opaque UID. The terminal never supplies a customer identity.
            String rawUid = request.nfcUid() == null ? "" : request.nfcUid().trim();
            log.info("Registered-card lookup terminal={} rawUid='{}' amount={} paymentReference={}",
                    terminal.getTerminalId(), rawUid, amount, paymentReference);
            if (rawUid.isEmpty()) {
                return unauthorized(
                        terminal.getTerminalId(),
                        terminal.getName(),
                        "CUSTOMER_AUTH_REQUIRED",
                        "A customer tap token or a registered NFC card is required",
                        amount,
                        paymentReference
                );
            }

            try {
                registeredCard = nfcCardService.findForPayment(rawUid).orElse(null);
            } catch (IllegalArgumentException ex) {
                log.info("Registered-card lookup rejected rawUid='{}': {}", rawUid, ex.getMessage());
                return unauthorized(
                        terminal.getTerminalId(),
                        terminal.getName(),
                        "INVALID_NFC_UID",
                        ex.getMessage(),
                        amount,
                        paymentReference
                );
            }

            if (registeredCard == null) {
                log.info("Registered-card lookup failed rawUid='{}': CARD_NOT_REGISTERED", rawUid);
                return unauthorized(
                        terminal.getTerminalId(),
                        terminal.getName(),
                        "CARD_NOT_REGISTERED",
                        "This NFC card is not registered to a ProxiPay account",
                        amount,
                        paymentReference
                );
            }
            if (!registeredCard.isActive()) {
                log.info("Registered-card lookup failed rawUid='{}': CARD_DISABLED", rawUid);
                return unauthorized(
                        terminal.getTerminalId(),
                        terminal.getName(),
                        "CARD_DISABLED",
                        "This NFC card is disabled",
                        amount,
                        paymentReference
                );
            }

            userId = registeredCard.getOwner().getId();
        }
        String payeeName = payeeTerminalName(terminal, registeredCard);
        Wallet wallet = walletRepository.findByUserIdForUpdate(userId).orElse(null);
        if (wallet == null) {
            return failed(
                    terminal,
                    payeeName,
                    "WALLET_NOT_FOUND",
                    "Customer wallet not found",
                    amount,
                    null,
                    paymentReference
            );
        }

        if (wallet.isBlocked()) {
            return unauthorized(
                    terminal.getTerminalId(),
                    payeeName,
                    "CARD_BLOCKED",
                    "Customer card is blocked",
                    amount,
                    paymentReference,
                    wallet.getBalance(),
                    TerminalMessages.blockedDisplay(),
                    TerminalMessages.blockedAnnounce()
            );
        }

        BigDecimal spentToday = cardControlsService.spentToday(wallet);
        if (spentToday.add(amount).compareTo(wallet.getDailyLimit()) > 0) {
            return failed(
                    terminal,
                    payeeName,
                    "DAILY_LIMIT_EXCEEDED",
                    "Daily spending limit reached",
                    amount,
                    wallet.getBalance(),
                    paymentReference,
                    TerminalMessages.limitDisplay(),
                    TerminalMessages.limitAnnounce()
            );
        }

        if (wallet.getBalance().compareTo(amount) < 0) {
            return insufficientBalance(
                    terminal, payeeName, amount, wallet.getBalance(), paymentReference);
        }

        wallet.debit(amount);
        if (authorization != null) {
            authorization.markUsed();
        }
        if (registeredCard != null) {
            registeredCard.markUsed();
        }

        String idempotencyKey = Hashing.sha256Hex(
                terminal.getTerminalId() + ":" + paymentReference
        );
        WalletTransaction transaction = new WalletTransaction(
                wallet,
                TransactionType.PAYMENT,
                PaymentProvider.TERMINAL_NFC,
                amount,
                wallet.getBalance(),
                TransactionStatus.SUCCESS,
                newReferenceId(),
                idempotencyKey,
                terminal.getTerminalId(),
                payeeName,
                paymentReference
        );
        transaction = transactionRepository.save(transaction);
        walletRepository.saveAndFlush(wallet);

        return new TerminalPaymentResponse(
                PaymentStatus.SUCCESS,
                "PAYMENT_SUCCESS",
                "Payment successful",
                transaction.getId(),
                transaction.getReferenceId(),
                paymentReference,
                terminal.getTerminalId(),
                payeeName,
                amount,
                wallet.getBalance(),
                transaction.getCreatedAt(),
                transaction.getCreatedAt().toEpochMilli(),
                false,
                TerminalMessages.successDisplay(payeeName, amount),
                TerminalMessages.successAnnounce(payeeName, amount)
        );
    }

    /**
     * The terminal shows the card label the customer set in the phone app so a
     * hardware tap detects the same name. Falls back to the terminal's own name
     * for phone-HCE taps or cards without a label.
     */
    private String payeeTerminalName(Terminal terminal, NfcCard card) {
        if (card != null && card.getLabel() != null && !card.getLabel().isBlank()) {
            return card.getLabel().trim();
        }
        return terminal.getName();
    }

    private TerminalPaymentResponse duplicateResponse(
            Terminal terminal,
            WalletTransaction existing,
            BigDecimal requestedAmount,
            String paymentReference
    ) {
        boolean sameAmount = existing.getAmount().compareTo(requestedAmount) == 0;
        String message = sameAmount
                ? "Payment reference was already processed; no money was deducted"
                : "Payment reference was already used with a different amount; no money was deducted";
        BigDecimal currentBalance = existing.getWallet().getBalance();
        String existingName = existing.getTerminalName() != null
                && !existing.getTerminalName().isBlank()
                ? existing.getTerminalName()
                : terminal.getName();

        return new TerminalPaymentResponse(
                PaymentStatus.DUPLICATE,
                "DUPLICATE_REFERENCE",
                message,
                existing.getId(),
                existing.getReferenceId(),
                paymentReference,
                terminal.getTerminalId(),
                existingName,
                existing.getAmount(),
                currentBalance,
                existing.getCreatedAt(),
                existing.getCreatedAt().toEpochMilli(),
                true,
                TerminalMessages.duplicateDisplay(paymentReference),
                TerminalMessages.duplicateAnnounce()
        );
    }

    private TerminalPaymentResponse insufficientBalance(
            Terminal terminal,
            String payeeName,
            BigDecimal amount,
            BigDecimal balance,
            String paymentReference
    ) {
        Instant now = Instant.now();
        return new TerminalPaymentResponse(
                PaymentStatus.INSUFFICIENT_BALANCE,
                "INSUFFICIENT_BALANCE",
                "Insufficient wallet balance",
                null,
                null,
                paymentReference,
                terminal.getTerminalId(),
                payeeName,
                amount,
                balance,
                now,
                now.toEpochMilli(),
                false,
                TerminalMessages.insufficientDisplay(balance),
                TerminalMessages.insufficientAnnounce()
        );
    }

    private TerminalPaymentResponse unauthorized(
            String terminalId,
            String terminalName,
            String reason,
            String message,
            BigDecimal amount,
            String paymentReference
    ) {
        return unauthorized(terminalId, terminalName, reason, message, amount, paymentReference, null,
                TerminalMessages.unauthorizedDisplay(reason), TerminalMessages.unauthorizedAnnounce());
    }

    private TerminalPaymentResponse unauthorized(
            String terminalId,
            String terminalName,
            String reason,
            String message,
            BigDecimal amount,
            String paymentReference,
            BigDecimal balance,
            String displayMessage,
            String announceMessage
    ) {
        Instant now = Instant.now();
        return new TerminalPaymentResponse(
                PaymentStatus.UNAUTHORIZED,
                reason,
                message,
                null,
                null,
                paymentReference,
                terminalId,
                terminalName,
                amount,
                balance,
                now,
                now.toEpochMilli(),
                false,
                displayMessage,
                announceMessage
        );
    }

    private TerminalPaymentResponse failed(
            Terminal terminal,
            String reason,
            String message,
            BigDecimal amount,
            BigDecimal balance,
            String paymentReference
    ) {
        return failed(
                terminal,
                terminal.getName(),
                reason,
                message,
                amount,
                balance,
                paymentReference,
                TerminalMessages.failedDisplay(reason),
                TerminalMessages.failedAnnounce()
        );
    }

    private TerminalPaymentResponse failed(
            Terminal terminal,
            String payeeName,
            String reason,
            String message,
            BigDecimal amount,
            BigDecimal balance,
            String paymentReference
    ) {
        return failed(
                terminal,
                payeeName,
                reason,
                message,
                amount,
                balance,
                paymentReference,
                TerminalMessages.failedDisplay(reason),
                TerminalMessages.failedAnnounce()
        );
    }

    private TerminalPaymentResponse failed(
            Terminal terminal,
            String payeeName,
            String reason,
            String message,
            BigDecimal amount,
            BigDecimal balance,
            String paymentReference,
            String displayMessage,
            String announceMessage
    ) {
        Instant now = Instant.now();
        return new TerminalPaymentResponse(
                PaymentStatus.FAILED,
                reason,
                message,
                null,
                null,
                paymentReference,
                terminal.getTerminalId(),
                payeeName,
                amount,
                balance,
                now,
                now.toEpochMilli(),
                false,
                displayMessage,
                announceMessage
        );
    }

    private BigDecimal validateAmount(BigDecimal rawAmount) {
        if (rawAmount == null) {
            throw new IllegalArgumentException("Amount is required");
        }
        if (rawAmount.compareTo(MIN_PAYMENT) < 0) {
            throw new IllegalArgumentException("Minimum payment amount is 1.00");
        }
        if (rawAmount.compareTo(MAX_PAYMENT) > 0) {
            throw new IllegalArgumentException("Maximum payment amount is 10000.00");
        }
        return rawAmount.setScale(2, RoundingMode.HALF_UP);
    }

    private String newReferenceId() {
        String random = UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
        return "TXN-" + random.substring(0, 24);
    }
}
