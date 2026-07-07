package com.wallet.transaction;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface TransactionRepository extends JpaRepository<Transaction, UUID> {

    Optional<Transaction> findByIdempotencyKey(String idempotencyKey);

    @Query("""
            SELECT t FROM Transaction t
            WHERE t.sourceWalletId = :walletId OR t.targetWalletId = :walletId
            ORDER BY t.createdAt DESC
            """)
    Page<Transaction> findAllForWallet(@Param("walletId") UUID walletId, Pageable pageable);
}
