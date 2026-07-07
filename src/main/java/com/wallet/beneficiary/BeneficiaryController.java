package com.wallet.beneficiary;

import com.wallet.common.dto.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/beneficiaries")
@RequiredArgsConstructor
public class BeneficiaryController {

    public record AddBeneficiaryRequest(
            @NotNull UUID walletId,
            @NotBlank @Size(max = 60) String nickname
    ) {}

    private final BeneficiaryService beneficiaryService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Beneficiary> add(Authentication auth,
                                        @Valid @RequestBody AddBeneficiaryRequest request) {
        return ApiResponse.ok(beneficiaryService.add(
                UUID.fromString(auth.getName()), request.walletId(), request.nickname()));
    }

    @GetMapping
    public ApiResponse<List<Beneficiary>> list(Authentication auth) {
        return ApiResponse.ok(beneficiaryService.list(UUID.fromString(auth.getName())));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<String> remove(Authentication auth, @PathVariable UUID id) {
        beneficiaryService.remove(UUID.fromString(auth.getName()), id);
        return ApiResponse.ok("Beneficiary removed");
    }
}
