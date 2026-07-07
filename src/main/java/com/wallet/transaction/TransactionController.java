package com.wallet.transaction;

import com.wallet.common.dto.ApiResponse;
import com.wallet.transaction.dto.TransactionDtos.TransactionResponse;
import com.wallet.transaction.dto.TransactionDtos.TransferRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/transactions")
@RequiredArgsConstructor
public class TransactionController {

    private final TransferService transferService;

    /**
     * Transfer money. The client MUST send an Idempotency-Key header
     * (e.g. a UUID generated per user action) — retries with the same key
     * return the original result instead of moving money twice.
     */
    @PostMapping("/transfer")
    public ApiResponse<TransactionResponse> transfer(
            Authentication auth,
            @PathVariable UUID walletId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        UUID userId = UUID.fromString(auth.getName());
        return ApiResponse.ok(transferService.transfer(userId, walletId, request, idempotencyKey));
    }

    @GetMapping
    public ApiResponse<Page<TransactionResponse>> history(
            Authentication auth,
            @PathVariable UUID walletId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(transferService.history(
                UUID.fromString(auth.getName()), walletId, PageRequest.of(page, Math.min(size, 100))));
    }
}
