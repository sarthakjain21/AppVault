package com.wallet.payment.dto;

import com.wallet.payment.PaymentOrder;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class PaymentDtos {

    private PaymentDtos() {}

    public record TopUpRequest(
            @NotNull UUID walletId,
            @NotNull @DecimalMin(value = "0.01") @Digits(integer = 15, fraction = 4) BigDecimal amount
    ) {}

    public record PaymentOrderResponse(
            UUID id,
            UUID walletId,
            BigDecimal amount,
            String currency,
            PaymentOrder.Status status,
            int attempts,
            String failureReason,
            Instant createdAt
    ) {
        public static PaymentOrderResponse from(PaymentOrder p) {
            return new PaymentOrderResponse(p.getId(), p.getWalletId(), p.getAmount(),
                    p.getCurrency(), p.getStatus(), p.getAttempts(), p.getFailureReason(),
                    p.getCreatedAt());
        }
    }
}
