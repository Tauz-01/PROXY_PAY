package com.proxipay.backend.repository;

import com.proxipay.backend.entity.NfcCard;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface NfcCardRepository extends JpaRepository<NfcCard, UUID> {

    Optional<NfcCard> findByCardUid(String cardUid);

    List<NfcCard> findByOwnerIdOrderByCreatedAtDesc(UUID ownerId);

    Optional<NfcCard> findByIdAndOwnerId(UUID id, UUID ownerId);

    /**
     * Locks the card row while a payment or registration is checking it. This
     * makes a concurrent disable/delete wait until the in-flight payment ends.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from NfcCard c where c.cardUid = :cardUid")
    Optional<NfcCard> findByCardUidForUpdate(@Param("cardUid") String cardUid);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from NfcCard c where c.id = :id and c.owner.id = :ownerId")
    Optional<NfcCard> findByIdAndOwnerIdForUpdate(
            @Param("id") UUID id,
            @Param("ownerId") UUID ownerId
    );
}
