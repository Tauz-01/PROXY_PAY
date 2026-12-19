package com.proxipay.backend.service;

import com.proxipay.backend.dto.AddMoneyRequest;
import com.proxipay.backend.dto.PageResponse;
import com.proxipay.backend.dto.TopUpResponse;
import com.proxipay.backend.dto.TransactionResponse;
import com.proxipay.backend.dto.WalletResponse;
import com.proxipay.backend.entity.TransactionStatus;
import com.proxipay.backend.entity.TransactionType;
import com.proxipay.backend.entity.User;
import com.proxipay.backend.entity.Wallet;
import com.proxipay.backend.entity.WalletTransaction;
import com.proxipay.backend.exception.BadRequestException;
import com.proxipay.backend.exception.ConflictException;
import com.proxipay.backend.exception.ResourceNotFoundException;
import com.proxipay.backend.repository.UserRepository;
import com.proxipay.backend.repository.WalletRepository;
import com.proxipay.backend.repository.WalletTransactionRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class WalletService {

    public static final BigDecimal MIN_TOP_UP = new BigDecimal("1.00");
    public static final BigDecimal MAX_TOP_UP = new BigDecimal("10000.00");

    private final UserRepository userRepository;
    private final WalletRepository walletRepository;
    private final WalletTransactionRepository transactionRepository;

    public WalletService(
            UserRepository userRepository,
            WalletRepository walletRepository,
            WalletTransactionRepository transactionRepository
    ) {
        this.userRepository = userRepository;
        this.walletRepository = walletRepository;
        this.transactionRepository = transactionRepository;
    }

    @Transactional(readOnly = true)
    public WalletResponse getWallet(UUID userId) {
        Wallet wallet = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Wallet not found for this account. Call POST /api/wallet to create it."
                ));
        return ApiMapper.toWalletResponse(wallet);
    }

    /**
     * Idempotent wallet creation. Registration already creates the wallet, so
     * this endpoint is mainly useful for recovery and for explicit client flows.
     */
    @Transactional
    public CreationResult createWallet(UUID userId) {
        Optional<Wallet> existing = walletRepository.findByUserId(userId);
        if (existing.isPresent()) {
            return new CreationResult(ApiMapper.toWalletResponse(existing.get()), false);
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User account not found"));
        Wallet wallet = walletRepository.saveAndFlush(new Wallet(user));
        return new CreationResult(ApiMapper.toWalletResponse(wallet), true);
    }

    /**
     * Simulated, backend-confirmed top-up. The wallet row is locked before the
     * idempotency check and credit, so concurrent retries cannot double-credit.
     */
    @Transactional
    public TopUpResponse addMoney(UUID userId, AddMoneyRequest request) {
        if (!request.provider().isTopUpProvider()) {
            throw new BadRequestException(
                    request.provider().name()
                            + " is not a top-up provider. Use UPI, PHONEPE, GOOGLE_PAY, BHIM_UPI or PAYTM."
            );
        }
        BigDecimal amount = validateAmount(request.amount());
        String idempotencyKey = request.clientRequestId().trim();

        Wallet wallet = walletRepository.findByUserIdForUpdate(userId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Wallet not found for this account. Call POST /api/wallet to create it."
                ));

        Optional<WalletTransaction> existing = transactionRepository
                .findByWalletIdAndIdempotencyKey(wallet.getId(), idempotencyKey);

        if (existing.isPresent()) {
            WalletTransaction transaction = existing.get();
            if (transaction.getAmount().compareTo(amount) != 0
                    || transaction.getProvider() != request.provider()) {
                throw new ConflictException(
                        "This clientRequestId was already used with different top-up details"
                );
            }
            return ApiMapper.toTopUpResponse(transaction, wallet.getBalance(), true);
        }

        wallet.credit(amount);

        WalletTransaction transaction = new WalletTransaction(
                wallet,
                TransactionType.ADD_MONEY,
                request.provider(),
                amount,
                wallet.getBalance(),
                TransactionStatus.SUCCESS,
                newReferenceId(),
                idempotencyKey
        );

        transaction = transactionRepository.save(transaction);
        walletRepository.saveAndFlush(wallet);

        return ApiMapper.toTopUpResponse(transaction, wallet.getBalance(), false);
    }

    @Transactional(readOnly = true)
    public PageResponse<TransactionResponse> getTransactions(
            UUID userId,
            String typeFilter,
            Pageable pageable
    ) {
        Wallet wallet = walletRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found for this account"));

        TransactionType type;
        try {
            type = TransactionType.fromApiValue(typeFilter);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(ex.getMessage());
        }

        Page<WalletTransaction> page = type == null
                ? transactionRepository.findByWalletId(wallet.getId(), pageable)
                : transactionRepository.findByWalletIdAndType(wallet.getId(), type, pageable);

        return PageResponse.from(page.map(ApiMapper::toTransactionResponse));
    }

    private BigDecimal validateAmount(BigDecimal rawAmount) {
        if (rawAmount == null) {
            throw new BadRequestException("Amount is required");
        }
        if (rawAmount.compareTo(MIN_TOP_UP) < 0) {
            throw new BadRequestException("Minimum top-up amount is 1.00");
        }
        if (rawAmount.compareTo(MAX_TOP_UP) > 0) {
            throw new BadRequestException("Maximum top-up amount is 10000.00");
        }
        return rawAmount.setScale(2, RoundingMode.HALF_UP);
    }

    private String newReferenceId() {
        String random = UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
        return "TXN-" + random.substring(0, 24);
    }

    public record CreationResult(WalletResponse wallet, boolean created) {
    }
}
