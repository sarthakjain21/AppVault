package com.wallet.transaction;

import com.wallet.common.exception.BusinessException;
import com.wallet.common.exception.ErrorCode;
import com.wallet.event.WalletEvents.TransferCompletedEvent;
import com.wallet.transaction.dto.TransactionDtos.TransactionResponse;
import com.wallet.transaction.dto.TransactionDtos.TransferRequest;
import com.wallet.wallet.LedgerEntry;
import com.wallet.wallet.LedgerEntryRepository;
import com.wallet.wallet.Wallet;
import com.wallet.wallet.WalletRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The heart of the wallet: atomic, idempotent, deadlock-free transfers.
 *
 * Guarantees and how each is achieved:
 *  1. Atomicity        — one @Transactional method: debit, credit, txn row and
 *                        both ledger rows commit or roll back together.
 *  2. No negative bal. — checked in Wallet.debit() under lock, plus a DB
 *                        CHECK (balance >= 0) as the final safety net.
 *  3. No double debit  — SELECT ... FOR UPDATE (pessimistic write lock) on
 *                        both wallets: concurrent transfers on the same wallet
 *                        serialize at the database.
 *  4. No deadlock      — locks are always acquired in a GLOBAL DETERMINISTIC
 *                        ORDER (by wallet UUID). Two transfers A→B and B→A
 *                        lock the same wallet first, so no circular wait.
 *  5. No duplicates    — client-supplied Idempotency-Key with a UNIQUE
 *                        constraint; a replay returns the original result.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TransferService {

    private final WalletRepository walletRepository;
    private final TransactionRepository transactionRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final CacheManager cacheManager;

    @Transactional
    public TransactionResponse transfer(UUID userId, UUID sourceWalletId,
                                        TransferRequest request, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BusinessException(ErrorCode.IDEMPOTENCY_KEY_REQUIRED,
                    "Idempotency-Key header is required");
        }
        if (sourceWalletId.equals(request.targetWalletId())) {
            throw new BusinessException(ErrorCode.SAME_WALLET_TRANSFER,
                    "Cannot transfer to the same wallet");
        }

        // ---- Idempotency: replay returns the original transaction ----
        Optional<Transaction> existing = transactionRepository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            log.info("Idempotent replay for key {}", idempotencyKey);
            return TransactionResponse.from(existing.get());
        }

        // ---- Deadlock avoidance: lock wallets in deterministic UUID order ----
        UUID first = sourceWalletId.compareTo(request.targetWalletId()) < 0
                ? sourceWalletId : request.targetWalletId();
        UUID second = first.equals(sourceWalletId) ? request.targetWalletId() : sourceWalletId;

        Wallet firstWallet = lockWallet(first);
        Wallet secondWallet = lockWallet(second);

        Wallet source = firstWallet.getId().equals(sourceWalletId) ? firstWallet : secondWallet;
        Wallet target = firstWallet.getId().equals(sourceWalletId) ? secondWallet : firstWallet;

        // ---- Business validation (under lock) ----
        if (!source.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.WALLET_NOT_FOUND, "Wallet not found");
        }
        if (!source.getCurrency().equals(target.getCurrency())) {
            throw new BusinessException(ErrorCode.CURRENCY_MISMATCH,
                    "Cross-currency transfers not supported");
        }

        // ---- Move the money (throws on insufficient funds / frozen wallet) ----
        source.debit(request.amount());
        target.credit(request.amount());

        Transaction txn = transactionRepository.save(Transaction.builder()
                .idempotencyKey(idempotencyKey)
                .type(Transaction.Type.TRANSFER)
                .status(Transaction.Status.COMPLETED)
                .sourceWalletId(source.getId())
                .targetWalletId(target.getId())
                .amount(request.amount())
                .currency(source.getCurrency())
                .description(request.description())
                .build());

        // ---- Double-entry ledger ----
        ledgerEntryRepository.save(LedgerEntry.builder()
                .transactionId(txn.getId()).walletId(source.getId())
                .direction(LedgerEntry.Direction.DEBIT)
                .amount(request.amount()).balanceAfter(source.getBalance())
                .build());
        ledgerEntryRepository.save(LedgerEntry.builder()
                .transactionId(txn.getId()).walletId(target.getId())
                .direction(LedgerEntry.Direction.CREDIT)
                .amount(request.amount()).balanceAfter(target.getBalance())
                .build());

        evictWalletCache(source, target);

        // Published to Kafka only AFTER this transaction commits (see DomainEventPublisher).
        eventPublisher.publishEvent(new TransferCompletedEvent(
                txn.getId(), source.getId(), target.getId(),
                source.getUserId(), target.getUserId(),
                request.amount(), source.getCurrency(), Instant.now()));

        log.info("Transfer {} completed: {} {} from {} to {}",
                txn.getId(), request.amount(), source.getCurrency(), source.getId(), target.getId());
        return TransactionResponse.from(txn);
    }

    /** History is ownership-checked: you can only list transactions of your own wallet. */
    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<TransactionResponse> history(
            UUID userId, UUID walletId, org.springframework.data.domain.Pageable pageable) {
        Wallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new BusinessException(ErrorCode.WALLET_NOT_FOUND, "Wallet not found"));
        if (!wallet.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.WALLET_NOT_FOUND, "Wallet not found");
        }
        return transactionRepository.findAllForWallet(walletId, pageable)
                .map(TransactionResponse::from);
    }

    private Wallet lockWallet(UUID walletId) {
        return walletRepository.findByIdForUpdate(walletId)
                .orElseThrow(() -> new BusinessException(ErrorCode.WALLET_NOT_FOUND, "Wallet not found"));
    }

    private void evictWalletCache(Wallet... wallets) {
        Cache cache = cacheManager.getCache("wallets");
        if (cache != null) {
            for (Wallet w : wallets) {
                cache.evict(w.getUserId() + ":" + w.getId());   // matches @Cacheable key
            }
        }
    }
}
