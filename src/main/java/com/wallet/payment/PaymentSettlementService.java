package com.wallet.payment;

import com.wallet.event.WalletEvents.PaymentCompletedEvent;
import com.wallet.transaction.Transaction;
import com.wallet.transaction.TransactionRepository;
import com.wallet.wallet.LedgerEntry;
import com.wallet.wallet.LedgerEntryRepository;
import com.wallet.wallet.Wallet;
import com.wallet.wallet.WalletRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Transactional state changes for payment orders, separated from the async
 * worker so each step runs in its own committed transaction (a crash between
 * steps leaves a consistent, reconcilable state — never a half-applied one).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentSettlementService {

    private final PaymentOrderRepository paymentOrderRepository;
    private final WalletRepository walletRepository;
    private final TransactionRepository transactionRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public void markProcessing(UUID orderId) {
        PaymentOrder order = paymentOrderRepository.findById(orderId).orElseThrow();
        order.setStatus(PaymentOrder.Status.PROCESSING);
        order.setProcessingSince(Instant.now());
        order.setAttempts(order.getAttempts() + 1);
    }

    /**
     * Credit uses OPTIMISTIC locking: no SELECT FOR UPDATE — Hibernate's
     * versioned UPDATE detects concurrent modification at commit and the
     * caller retries. Good fit here: top-up contention on one wallet is rare.
     */
    @CacheEvict(cacheNames = "wallets", key = "#result")   // result = "userId:walletId" cache key
    @Transactional
    public String settleSuccess(UUID orderId) {
        PaymentOrder order = paymentOrderRepository.findById(orderId).orElseThrow();
        if (order.getStatus() == PaymentOrder.Status.SUCCESS) {
            Wallet w = walletRepository.findById(order.getWalletId()).orElseThrow();
            return w.getUserId() + ":" + w.getId();   // idempotent: already settled
        }

        Wallet wallet = walletRepository.findById(order.getWalletId()).orElseThrow();
        wallet.credit(order.getAmount());

        Transaction txn = transactionRepository.save(Transaction.builder()
                .idempotencyKey("payment-" + order.getId())   // derived → naturally unique
                .type(Transaction.Type.DEPOSIT)
                .status(Transaction.Status.COMPLETED)
                .targetWalletId(wallet.getId())
                .amount(order.getAmount())
                .currency(order.getCurrency())
                .description("Wallet top-up via payment " + order.getId())
                .build());

        ledgerEntryRepository.save(LedgerEntry.builder()
                .transactionId(txn.getId()).walletId(wallet.getId())
                .direction(LedgerEntry.Direction.CREDIT)
                .amount(order.getAmount()).balanceAfter(wallet.getBalance())
                .build());

        order.setStatus(PaymentOrder.Status.SUCCESS);

        eventPublisher.publishEvent(new PaymentCompletedEvent(
                order.getId(), wallet.getId(), wallet.getUserId(),
                order.getAmount(), order.getCurrency(), "SUCCESS", Instant.now()));

        log.info("Payment {} settled: +{} {} to wallet {}",
                order.getId(), order.getAmount(), order.getCurrency(), wallet.getId());
        return wallet.getUserId() + ":" + wallet.getId();
    }

    @Transactional
    public void markFailed(UUID orderId, String reason) {
        PaymentOrder order = paymentOrderRepository.findById(orderId).orElseThrow();
        if (order.getStatus() == PaymentOrder.Status.SUCCESS) {
            return;   // never fail an already-settled order
        }
        order.setStatus(PaymentOrder.Status.FAILED);
        order.setFailureReason(reason);
    }
}
