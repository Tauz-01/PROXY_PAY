package com.proxipay.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "wallet_transactions",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_wallet_transactions_reference",
                        columnNames = "reference_id"
                ),
                @UniqueConstraint(
                        name = "uk_wallet_transactions_idempotency",
                        columnNames = {"wallet_id", "idempotency_key"}
                ),
                @UniqueConstraint(
                        name = "uk_wallet_transactions_terminal_reference",
                        columnNames = {"terminal_id", "terminal_reference"}
                )
        },
        indexes = {
                @Index(
                        name = "idx_wallet_transactions_wallet_created",
                        columnList = "wallet_id, created_at"
                ),
                @Index(
                        name = "idx_wallet_transactions_terminal",
                        columnList = "terminal_id, created_at"
                )
        }
)
public class WalletTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "wallet_id", nullable = false)
    private Wallet wallet;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TransactionType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private PaymentProvider provider;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(name = "balance_after", nullable = false, precision = 19, scale = 2)
    private BigDecimal balanceAfter;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TransactionStatus status;

    @Column(name = "reference_id", nullable = false, length = 40)
    private String referenceId;

    @Column(name = "idempotency_key", nullable = false, length = 64)
    private String idempotencyKey;

    @Column(name = "terminal_id", length = 40)
    private String terminalId;

    @Column(name = "terminal_name", length = 80)
    private String terminalName;

    @Column(name = "terminal_reference", length = 64)
    private String terminalReference;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected WalletTransaction() {
        // Required by JPA.
    }

    public WalletTransaction(
            Wallet wallet,
            TransactionType type,
            PaymentProvider provider,
            BigDecimal amount,
            BigDecimal balanceAfter,
            TransactionStatus status,
            String referenceId,
            String idempotencyKey
    ) {
        this.wallet = wallet;
        this.type = type;
        this.provider = provider;
        this.amount = amount;
        this.balanceAfter = balanceAfter;
        this.status = status;
        this.referenceId = referenceId;
        this.idempotencyKey = idempotencyKey;
    }

    public WalletTransaction(
            Wallet wallet,
            TransactionType type,
            PaymentProvider provider,
            BigDecimal amount,
            BigDecimal balanceAfter,
            TransactionStatus status,
            String referenceId,
            String idempotencyKey,
            String terminalId,
            String terminalName,
            String terminalReference
    ) {
        this(wallet, type, provider, amount, balanceAfter, status, referenceId, idempotencyKey);
        this.terminalId = terminalId;
        this.terminalName = terminalName;
        this.terminalReference = terminalReference;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public Wallet getWallet() {
        return wallet;
    }

    public TransactionType getType() {
        return type;
    }

    public PaymentProvider getProvider() {
        return provider;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public BigDecimal getBalanceAfter() {
        return balanceAfter;
    }

    public TransactionStatus getStatus() {
        return status;
    }

    public void setStatus(TransactionStatus status) {
        this.status = status;
    }

    public void setBalanceAfter(BigDecimal balanceAfter) {
        this.balanceAfter = balanceAfter;
    }

    public String getReferenceId() {
        return referenceId;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getTerminalId() {
        return terminalId;
    }

    public String getTerminalName() {
        return terminalName;
    }

    public String getTerminalReference() {
        return terminalReference;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
