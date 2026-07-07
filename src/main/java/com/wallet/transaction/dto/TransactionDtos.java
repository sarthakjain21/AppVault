package com.wallet.transaction.dto;

import com.wallet.transaction.Transaction;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class TransactionDtos {

    private TransactionDtos() {}

    public record TransferRequest(
            @NotNull UUID targetWalletId,
            @NotNull @DecimalMin(value = "0.01") @Digits(integer = 15, fraction = 4) BigDecimal amount,
            @Size(max = 255) String description
    ) {}

    public record TransactionResponse(
            UUID id,
            String idempotencyKey,
            Transaction.Type type,
            Transaction.Status status,
            UUID sourceWalletId,
            UUID targetWalletId,
            BigDecimal amount,
            String currency,
            String description,
            String failureReason,
            Instant createdAt
    ) {
        public static TransactionResponse from(Transaction t) {
            return new TransactionResponse(t.getId(), t.getIdempotencyKey(), t.getType(),
                    t.getStatus(), t.getSourceWalletId(), t.getTargetWalletId(), t.getAmount(),
                    t.getCurrency(), t.getDescription(), t.getFailureReason(), t.getCreatedAt());
        }
    }
}
