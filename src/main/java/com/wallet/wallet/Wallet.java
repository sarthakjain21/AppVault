package com.wallet.wallet;

import com.wallet.common.exception.BusinessException;
import com.wallet.common.exception.ErrorCode;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "wallets")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Wallet {

    public enum Status { ACTIVE, FROZEN, CLOSED }

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(nullable = false, length = 3)
    private String currency;

    /** BigDecimal + NUMERIC(19,4). Never double — 0.1 + 0.2 != 0.3 in binary. */
    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal balance;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    /**
     * Optimistic locking: Hibernate appends `WHERE version = ?` to UPDATEs.
     * If another transaction changed the row first, 0 rows match →
     * OptimisticLockingFailureException → caller retries.
     */
    @Version
    private long version;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private Instant updatedAt;

    // ---- Domain behaviour lives on the entity, not scattered in services ----

    public void assertActive() {
        if (status != Status.ACTIVE) {
            throw new BusinessException(ErrorCode.WALLET_NOT_ACTIVE,
                    "Wallet is " + status + ", operation not allowed");
        }
    }

    public void debit(BigDecimal amount) {
        assertActive();
        if (balance.compareTo(amount) < 0) {
            throw new BusinessException(ErrorCode.INSUFFICIENT_BALANCE,
                    "Insufficient balance");
        }
        balance = balance.subtract(amount);
    }

    public void credit(BigDecimal amount) {
        assertActive();
        balance = balance.add(amount);
    }
}
