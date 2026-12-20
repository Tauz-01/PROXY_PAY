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
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.util.UUID;

/**
 * Binds an opaque NFC UID to exactly one customer. A card can be linked either
 * at a terminal (customer tap token + authenticated terminal) or from the
 * customer's phone (authenticated app user submits the UID read by the phone).
 */
@Entity
@Table(
        name = "nfc_cards",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_nfc_cards_uid",
                columnNames = "card_uid"
        ),
        indexes = @Index(name = "idx_nfc_cards_owner", columnList = "owner_id")
)
public class NfcCard {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id", nullable = false)
    private User owner;

    @Column(name = "card_uid", nullable = false, length = 64)
    private String cardUid;

    @Column(length = 80)
    private String label;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "last_used_at")
    private Instant lastUsedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected NfcCard() {
        // Required by JPA.
    }

    public NfcCard(User owner, String cardUid, String label) {
        this.owner = owner;
        this.cardUid = cardUid;
        this.label = label;
        this.active = true;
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

    public void markUsed() {
        this.lastUsedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public User getOwner() {
        return owner;
    }

    /** Used only by the explicit, user-confirmed card claim flow. */
    public void setOwner(User owner) {
        this.owner = owner;
    }

    public String getCardUid() {
        return cardUid;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
