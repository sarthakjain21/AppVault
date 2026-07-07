package com.wallet.wallet;

import com.wallet.common.exception.BusinessException;
import com.wallet.common.exception.ErrorCode;
import com.wallet.user.User;
import com.wallet.wallet.dto.WalletDtos.BalanceHistoryEntry;
import com.wallet.wallet.dto.WalletDtos.WalletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class WalletService {

    public static final String DEFAULT_CURRENCY = "INR";

    private final WalletRepository walletRepository;
    private final LedgerEntryRepository ledgerEntryRepository;

    @Transactional
    public Wallet createWalletFor(User user) {
        return walletRepository.save(Wallet.builder()
                .userId(user.getId())
                .currency(DEFAULT_CURRENCY)
                .balance(BigDecimal.ZERO)
                .status(Wallet.Status.ACTIVE)
                .build());
    }

    @Transactional(readOnly = true)
    public List<WalletResponse> myWallets(UUID userId) {
        return walletRepository.findByUserId(userId).stream()
                .map(WalletResponse::from)
                .toList();
    }

    /**
     * Cache-aside on wallet reads. Writers (transfer/deposit/freeze) evict
     * this key, so a stale balance lives at most one write behind — and the
     * DB, not the cache, is always the source of truth for money decisions.
     *
     * The key includes userId ON PURPOSE: a key of walletId alone would let a
     * non-owner hit a cache entry populated by the owner, silently bypassing
     * the ownership check inside this method (checks only run on cache MISS).
     */
    @Cacheable(cacheNames = "wallets", key = "#userId + ':' + #walletId")
    @Transactional(readOnly = true)
    public WalletResponse getWallet(UUID userId, UUID walletId) {
        return WalletResponse.from(getOwnedWallet(userId, walletId));
    }

    @Transactional(readOnly = true)
    public Page<BalanceHistoryEntry> balanceHistory(UUID userId, UUID walletId, Pageable pageable) {
        getOwnedWallet(userId, walletId);   // ownership check
        return ledgerEntryRepository.findByWalletIdOrderByCreatedAtDesc(walletId, pageable)
                .map(BalanceHistoryEntry::from);
    }

    @CacheEvict(cacheNames = "wallets", key = "#userId + ':' + #walletId")
    @Transactional
    public WalletResponse freeze(UUID userId, UUID walletId) {
        Wallet wallet = getOwnedWallet(userId, walletId);
        wallet.assertActive();
        wallet.setStatus(Wallet.Status.FROZEN);
        return WalletResponse.from(wallet);
    }

    @CacheEvict(cacheNames = "wallets", key = "#userId + ':' + #walletId")
    @Transactional
    public WalletResponse unfreeze(UUID userId, UUID walletId) {
        Wallet wallet = getOwnedWallet(userId, walletId);
        if (wallet.getStatus() != Wallet.Status.FROZEN) {
            throw new BusinessException(ErrorCode.WALLET_NOT_ACTIVE, "Wallet is not frozen");
        }
        wallet.setStatus(Wallet.Status.ACTIVE);
        return WalletResponse.from(wallet);
    }

    @CacheEvict(cacheNames = "wallets", key = "#userId + ':' + #walletId")
    @Transactional
    public WalletResponse close(UUID userId, UUID walletId) {
        Wallet wallet = getOwnedWallet(userId, walletId);
        if (wallet.getBalance().compareTo(BigDecimal.ZERO) != 0) {
            throw new BusinessException(ErrorCode.WALLET_NOT_ACTIVE,
                    "Withdraw remaining balance before closing");
        }
        wallet.setStatus(Wallet.Status.CLOSED);
        return WalletResponse.from(wallet);
    }

    Wallet getOwnedWallet(UUID userId, UUID walletId) {
        Wallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new BusinessException(ErrorCode.WALLET_NOT_FOUND, "Wallet not found"));
        if (!wallet.getUserId().equals(userId)) {
            // 404, not 403: do not confirm that the wallet exists.
            throw new BusinessException(ErrorCode.WALLET_NOT_FOUND, "Wallet not found");
        }
        return wallet;
    }
}
