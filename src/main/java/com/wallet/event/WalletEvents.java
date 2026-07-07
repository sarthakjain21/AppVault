package com.wallet.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Immutable event payloads published to Kafka after commit. */
public final class WalletEvents {

    private WalletEvents() {}

    /** Topic names, centralised. Consumers and producers share these constants. */
    public static final String TOPIC_TRANSFER_COMPLETED = "wallet.transfer.completed";
    public static final String TOPIC_PAYMENT_COMPLETED = "wallet.payment.completed";

    public record TransferCompletedEvent(
            UUID transactionId,
            UUID sourceWalletId,
            UUID targetWalletId,
            UUID sourceUserId,
            UUID targetUserId,
            BigDecimal amount,
            String currency,
            Instant occurredAt
    ) {}

    public record PaymentCompletedEvent(
            UUID paymentOrderId,
            UUID walletId,
            UUID userId,
            BigDecimal amount,
            String currency,
            String status,
            Instant occurredAt
    ) {}
}
