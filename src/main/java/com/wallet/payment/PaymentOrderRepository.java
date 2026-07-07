package com.wallet.payment;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentOrderRepository extends JpaRepository<PaymentOrder, UUID> {

    Optional<PaymentOrder> findByIdempotencyKey(String idempotencyKey);

    /** Orders stuck in PROCESSING past the timeout — picked up by the reconciliation job. */
    List<PaymentOrder> findByStatusAndProcessingSinceBefore(PaymentOrder.Status status, Instant cutoff);
}
