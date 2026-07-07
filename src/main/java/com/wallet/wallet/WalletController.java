package com.wallet.wallet;

import com.wallet.common.dto.ApiResponse;
import com.wallet.wallet.dto.WalletDtos.BalanceHistoryEntry;
import com.wallet.wallet.dto.WalletDtos.WalletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/wallets")
@RequiredArgsConstructor
public class WalletController {

    private final WalletService walletService;

    @GetMapping
    public ApiResponse<List<WalletResponse>> myWallets(Authentication auth) {
        return ApiResponse.ok(walletService.myWallets(userId(auth)));
    }

    @GetMapping("/{walletId}")
    public ApiResponse<WalletResponse> get(Authentication auth, @PathVariable UUID walletId) {
        return ApiResponse.ok(walletService.getWallet(userId(auth), walletId));
    }

    @GetMapping("/{walletId}/history")
    public ApiResponse<Page<BalanceHistoryEntry>> history(
            Authentication auth,
            @PathVariable UUID walletId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(walletService.balanceHistory(
                userId(auth), walletId, PageRequest.of(page, Math.min(size, 100))));
    }

    @PostMapping("/{walletId}/freeze")
    public ApiResponse<WalletResponse> freeze(Authentication auth, @PathVariable UUID walletId) {
        return ApiResponse.ok(walletService.freeze(userId(auth), walletId));
    }

    @PostMapping("/{walletId}/unfreeze")
    public ApiResponse<WalletResponse> unfreeze(Authentication auth, @PathVariable UUID walletId) {
        return ApiResponse.ok(walletService.unfreeze(userId(auth), walletId));
    }

    @PostMapping("/{walletId}/close")
    public ApiResponse<WalletResponse> close(Authentication auth, @PathVariable UUID walletId) {
        return ApiResponse.ok(walletService.close(userId(auth), walletId));
    }

    private UUID userId(Authentication auth) {
        return UUID.fromString(auth.getName());
    }
}
