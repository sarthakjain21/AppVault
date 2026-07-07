package com.wallet.beneficiary;

import com.wallet.common.exception.BusinessException;
import com.wallet.common.exception.ErrorCode;
import com.wallet.wallet.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BeneficiaryService {

    private final BeneficiaryRepository beneficiaryRepository;
    private final WalletRepository walletRepository;

    @Transactional
    public Beneficiary add(UUID userId, UUID walletId, String nickname) {
        walletRepository.findById(walletId)
                .orElseThrow(() -> new BusinessException(ErrorCode.WALLET_NOT_FOUND, "Wallet not found"));
        if (beneficiaryRepository.existsByUserIdAndWalletId(userId, walletId)) {
            throw new BusinessException(ErrorCode.CONFLICT, "Beneficiary already added");
        }
        return beneficiaryRepository.save(Beneficiary.builder()
                .userId(userId).walletId(walletId).nickname(nickname).build());
    }

    @Transactional(readOnly = true)
    public List<Beneficiary> list(UUID userId) {
        return beneficiaryRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    @Transactional
    public void remove(UUID userId, UUID beneficiaryId) {
        Beneficiary beneficiary = beneficiaryRepository.findByIdAndUserId(beneficiaryId, userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Beneficiary not found"));
        beneficiaryRepository.delete(beneficiary);
    }
}
