package com.wallet.wallet.dto;

import com.wallet.wallet.LedgerEntry;
import com.wallet.wallet.Wallet;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class WalletDtos {

    private WalletDtos() {}

    public record WalletResponse(
            UUID id,
            UUID userId,
            String currency,
            BigDecimal balance,
            Wallet.Status status,
            Instant createdAt
    ) {
        public static WalletResponse from(Wallet w) {
            return new WalletResponse(w.getId(), w.getUserId(), w.getCurrency(),
                    w.getBalance(), w.getStatus(), w.getCreatedAt());
        }
    }

    public record BalanceHistoryEntry(
            UUID transactionId,
            LedgerEntry.Direction direction,
            BigDecimal amount,
            BigDecimal balanceAfter,
            Instant timestamp
    ) {
        public static BalanceHistoryEntry from(LedgerEntry e) {
            return new BalanceHistoryEntry(e.getTransactionId(), e.getDirection(),
                    e.getAmount(), e.getBalanceAfter(), e.getCreatedAt());
        }
    }
}
