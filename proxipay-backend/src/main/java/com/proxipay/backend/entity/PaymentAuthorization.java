package com.proxipay.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A short-lived, single-use token that proves the customer approved a tap.
 * The token is shown to the phone and forwarded by the ESP32 to the backend.
 * An NFC UID is never used as payment authorization.
 */
@Entity
@Table(
        name = "payment_authorizations",
        indexes = {
                @Index(name = "idx_payment_authorizations_user", columnList = "user_id"),
                @Index(name = "idx_payment_authorizations_expiry", columnList = "expires_at"),
                // Covers the hot "newest pending tap" query the terminal polls:
                // used_at IS NULL AND expires_at > now ORDER BY created_at DESC.
                @Index(
                        name = "idx_payment_authorizations_pending",
                        columnList = "used_at, expires_at, created_at"
                )
        }
)
public class PaymentAuthorization {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "token_hash", nullable = false, length = 100)
    private String tokenHash;

    /**
     * Raw tap token kept only so the demo terminal can pick up a freshly
     * authorized tap without the customer copying the token. Cleared/ignored
     * once the authorization is used or expired. Never returned to normal
     * customer API callers.
     */
    @Column(name = "raw_token", length = 200)
    private String rawToken;

    @Column(name = "max_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal maxAmount;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    /**
     * Optional restriction: when present, the token can only be used at this terminal.
     */
    @Column(name = "terminal_id", length = 40)
    private String terminalId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PaymentAuthorization() {
        // Required by JPA.
    }

    public PaymentAuthorization(
            User user,
            String tokenHash,
            BigDecimal maxAmount,
            Instant expiresAt,
            String terminalId
    ) {
        this.user = user;
        this.tokenHash = tokenHash;
        this.maxAmount = maxAmount;
        this.expiresAt = expiresAt;
        this.terminalId = terminalId;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }

    public void markUsed() {
        this.usedAt = Instant.now();
    }

    public boolean isUsed() {
        return usedAt != null;
    }

    public boolean isExpired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    public UUID getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public String getRawToken() {
        return rawToken;
    }

    public void setRawToken(String rawToken) {
        this.rawToken = rawToken;
    }

    public BigDecimal getMaxAmount() {
        return maxAmount;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    public String getTerminalId() {
        return terminalId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
