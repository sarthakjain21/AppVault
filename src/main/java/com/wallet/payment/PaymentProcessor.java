package com.wallet.payment;

import com.wallet.redis.RedisLockService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Asynchronous worker for the mock gateway.
 *
 * State machine: CREATED → PROCESSING → SUCCESS | FAILED (after N retries).
 *
 * Concurrency notes:
 *  - A Redis distributed lock guards each order so two app instances (or a
 *    retry overlapping a slow first run) can't process the same order twice.
 *  - Settlement (the wallet credit) uses OPTIMISTIC locking with a retry
 *    loop — deliberately different from the transfer's pessimistic approach,
 *    so both strategies exist in the codebase for comparison.
 *
 * Deterministic mock PSP for testing:
 *  - amount ending .13 → hard DECLINE (retries won't help, fails fast)
 *  - amount ending .99 → transient errors, succeeds on the final attempt
 *  - anything else     → success on first attempt
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentProcessor {

    private final PaymentOrderRepository paymentOrderRepository;
    private final PaymentSettlementService settlementService;
    private final RedisLockService lockService;

    @Value("${app.payment.max-retries}")
    private int maxRetries;

    @Value("${app.payment.processing-timeout-seconds}")
    private long processingTimeoutSeconds;

    @Async
    public void processAsync(UUID orderId) {
        String lockKey = "payment:" + orderId;
        String token = lockService.tryLock(lockKey, Duration.ofMinutes(2));
        if (token == null) {
            log.warn("Order {} already being processed elsewhere, skipping", orderId);
            return;
        }
        try {
            settlementService.markProcessing(orderId);

            for (int attempt = 1; attempt <= maxRetries; attempt++) {
                PspResult result = chargeMockPsp(orderId, attempt);
                switch (result) {
                    case SUCCESS -> {
                        settleWithOptimisticRetry(orderId);
                        return;
                    }
                    case DECLINED -> {
                        settlementService.markFailed(orderId, "Card declined by issuer");
                        return;
                    }
                    case TRANSIENT_ERROR -> {
                        log.warn("Order {} attempt {}/{} failed transiently, backing off",
                                orderId, attempt, maxRetries);
                        sleep(Duration.ofMillis(200L * (1L << attempt)));  // exponential backoff
                    }
                }
            }
            settlementService.markFailed(orderId, "PSP unreachable after " + maxRetries + " attempts");
        } finally {
            lockService.unlock(lockKey, token);
        }
    }

    /** Optimistic-lock retry: reload + reapply on version conflict. */
    private void settleWithOptimisticRetry(UUID orderId) {
        for (int i = 1; i <= 3; i++) {
            try {
                settlementService.settleSuccess(orderId);
                return;
            } catch (OptimisticLockingFailureException e) {
                log.warn("Version conflict crediting wallet for order {} (attempt {}/3)", orderId, i);
                sleep(Duration.ofMillis(50L * i));
            }
        }
        settlementService.markFailed(orderId, "Could not credit wallet due to contention");
    }

    /**
     * Reconciliation job: any order stuck in PROCESSING longer than the
     * timeout (worker crashed mid-flight) is failed so money state is never
     * ambiguous. Real systems reconcile against the PSP's records instead.
     */
    @Scheduled(fixedDelayString = "30000")
    public void failStuckOrders() {
        Instant cutoff = Instant.now().minusSeconds(processingTimeoutSeconds);
        paymentOrderRepository
                .findByStatusAndProcessingSinceBefore(PaymentOrder.Status.PROCESSING, cutoff)
                .forEach(order -> {
                    log.warn("Order {} timed out in PROCESSING", order.getId());
                    settlementService.markFailed(order.getId(), "Processing timeout");
                });
    }

    // ------------------------------------------------------------- mock PSP

    private enum PspResult { SUCCESS, TRANSIENT_ERROR, DECLINED }

    private PspResult chargeMockPsp(UUID orderId, int attempt) {
        PaymentOrder order = paymentOrderRepository.findById(orderId).orElseThrow();
        sleep(Duration.ofMillis(300));   // simulated network latency

        int cents = order.getAmount()
                .remainder(java.math.BigDecimal.ONE)
                .movePointRight(2).abs().intValue();
        if (cents == 13) return PspResult.DECLINED;
        if (cents == 99 && attempt < maxRetries) return PspResult.TRANSIENT_ERROR;
        return PspResult.SUCCESS;
    }

    private void sleep(Duration d) {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
