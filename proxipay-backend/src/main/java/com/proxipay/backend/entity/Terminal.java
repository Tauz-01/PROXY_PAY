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
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.util.UUID;

/**
 * A merchant NFC terminal. Only a BCrypt hash of the terminal API key is
 * persisted; the plaintext key is returned once at registration/rotation.
 */
@Entity
@Table(
        name = "terminals",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_terminals_terminal_id",
                columnNames = "terminal_id"
        ),
        indexes = @Index(name = "idx_terminals_owner", columnList = "owner_id")
)
public class Terminal {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "terminal_id", nullable = false, length = 40)
    private String terminalId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id", nullable = false)
    private User owner;

    @Column(nullable = false, length = 80)
    private String name;

    @Column(length = 120)
    private String location;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TerminalStatus status;

    @Column(name = "api_key_hash", nullable = false, length = 100)
    private String apiKeyHash;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Terminal() {
        // Required by JPA.
    }

    public Terminal(
            String terminalId,
            User owner,
            String name,
            String location,
            TerminalStatus status,
            String apiKeyHash
    ) {
        this.terminalId = terminalId;
        this.owner = owner;
        this.name = name;
        this.location = location;
        this.status = status;
        this.apiKeyHash = apiKeyHash;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public void setStatus(TerminalStatus status) {
        this.status = status;
    }

    public void setApiKeyHash(String apiKeyHash) {
        this.apiKeyHash = apiKeyHash;
    }

    public UUID getId() {
        return id;
    }

    public String getTerminalId() {
        return terminalId;
    }

    public User getOwner() {
        return owner;
    }

    public String getName() {
        return name;
    }

    public String getLocation() {
        return location;
    }

    public TerminalStatus getStatus() {
        return status;
    }

    public String getApiKeyHash() {
        return apiKeyHash;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
