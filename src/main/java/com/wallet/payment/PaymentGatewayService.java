package com.wallet.payment;

import com.wallet.common.exception.BusinessException;
import com.wallet.common.exception.ErrorCode;
import com.wallet.payment.dto.PaymentDtos.PaymentOrderResponse;
import com.wallet.payment.dto.PaymentDtos.TopUpRequest;
import com.wallet.wallet.Wallet;
import com.wallet.wallet.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Public API of the mock payment gateway: accept a top-up order
 * synchronously (CREATED), process it asynchronously (PaymentProcessor).
 * The client polls GET /payments/{id} — exactly how real PSP flows behave.
 */
@Service
@RequiredArgsConstructor
public class PaymentGatewayService {

    private final PaymentOrderRepository paymentOrderRepository;
    private final WalletRepository walletRepository;
    private final PaymentProcessor paymentProcessor;

    @Transactional
    public PaymentOrderResponse createTopUp(UUID userId, TopUpRequest request, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BusinessException(ErrorCode.IDEMPOTENCY_KEY_REQUIRED,
                    "Idempotency-Key header is required");
        }
        // Duplicate request detection: same key → same order, no double charge.
        Optional<PaymentOrder> existing = paymentOrderRepository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return PaymentOrderResponse.from(existing.get());
        }

        Wallet wallet = walletRepository.findById(request.walletId())
                .orElseThrow(() -> new BusinessException(ErrorCode.WALLET_NOT_FOUND, "Wallet not found"));
        if (!wallet.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.WALLET_NOT_FOUND, "Wallet not found");
        }
        wallet.assertActive();

        PaymentOrder order = paymentOrderRepository.save(PaymentOrder.builder()
                .idempotencyKey(idempotencyKey)
                .walletId(wallet.getId())
                .amount(request.amount())
                .currency(wallet.getCurrency())
                .status(PaymentOrder.Status.CREATED)
                .attempts(0)
                .build());

        paymentProcessor.processAsync(order.getId());   // fire-and-poll
        return PaymentOrderResponse.from(order);
    }

    @Transactional(readOnly = true)
    public PaymentOrderResponse getOrder(UUID userId, UUID orderId) {
        PaymentOrder order = paymentOrderRepository.findById(orderId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_NOT_FOUND, "Payment not found"));
        Wallet wallet = walletRepository.findById(order.getWalletId()).orElseThrow();
        if (!wallet.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.PAYMENT_NOT_FOUND, "Payment not found");
        }
        return PaymentOrderResponse.from(order);
    }
}
