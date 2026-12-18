package com.proxipay.backend.repository;

import com.proxipay.backend.entity.TransactionStatus;
import com.proxipay.backend.entity.TransactionType;
import com.proxipay.backend.entity.WalletTransaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface WalletTransactionRepository extends JpaRepository<WalletTransaction, UUID> {

    Optional<WalletTransaction> findByWalletIdAndIdempotencyKey(UUID walletId, String idempotencyKey);

    Optional<WalletTransaction> findByTerminalIdAndTerminalReference(
            String terminalId,
            String terminalReference
    );

    Page<WalletTransaction> findByWalletId(UUID walletId, Pageable pageable);

    Page<WalletTransaction> findByWalletIdAndType(UUID walletId, TransactionType type, Pageable pageable);

    long countByWalletId(UUID walletId);

    @Query("""
            select coalesce(sum(t.amount), 0)
            from WalletTransaction t
            where t.wallet.id = :walletId
              and t.type = :type
              and t.status = :status
              and t.createdAt >= :start
              and t.createdAt < :end
            """)
    BigDecimal sumAmountBetween(
            @Param("walletId") UUID walletId,
            @Param("type") TransactionType type,
            @Param("status") TransactionStatus status,
            @Param("start") Instant start,
            @Param("end") Instant end
    );
}
