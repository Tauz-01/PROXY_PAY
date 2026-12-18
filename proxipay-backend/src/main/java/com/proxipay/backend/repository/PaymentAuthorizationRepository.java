package com.proxipay.backend.repository;

import com.proxipay.backend.entity.PaymentAuthorization;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface PaymentAuthorizationRepository extends JpaRepository<PaymentAuthorization, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from PaymentAuthorization a where a.id = :id")
    Optional<PaymentAuthorization> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Newest still-valid tap authorization that a demo terminal may pick up
     * automatically after the customer confirms on the phone.
     */
    Optional<PaymentAuthorization> findFirstByUsedAtIsNullAndExpiresAtAfterAndRawTokenIsNotNullOrderByCreatedAtDesc(
            Instant now
    );
}
