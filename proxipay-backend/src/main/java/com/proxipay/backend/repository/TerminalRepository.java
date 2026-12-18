package com.proxipay.backend.repository;

import com.proxipay.backend.entity.Terminal;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TerminalRepository extends JpaRepository<Terminal, UUID> {

    Optional<Terminal> findByTerminalId(String terminalId);

    Optional<Terminal> findByTerminalIdAndOwnerId(String terminalId, UUID ownerId);

    List<Terminal> findByOwnerIdOrderByCreatedAtDesc(UUID ownerId);

    boolean existsByTerminalId(String terminalId);

    /**
     * Serialises all payments from one terminal and lets the service re-check
     * the terminal status and duplicate payment reference under the lock.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Terminal t where t.terminalId = :terminalId")
    Optional<Terminal> findByTerminalIdForUpdate(@Param("terminalId") String terminalId);
}
