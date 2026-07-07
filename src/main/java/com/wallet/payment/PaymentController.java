package com.wallet.payment;

import com.wallet.common.dto.ApiResponse;
import com.wallet.payment.dto.PaymentDtos.PaymentOrderResponse;
import com.wallet.payment.dto.PaymentDtos.TopUpRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentGatewayService paymentGatewayService;

    /** Returns 202: the order is accepted; poll GET /{id} for the outcome. */
    @PostMapping("/topup")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<PaymentOrderResponse> topUp(
            Authentication auth,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody TopUpRequest request) {
        return ApiResponse.ok(paymentGatewayService.createTopUp(
                UUID.fromString(auth.getName()), request, idempotencyKey));
    }

    @GetMapping("/{orderId}")
    public ApiResponse<PaymentOrderResponse> get(Authentication auth, @PathVariable UUID orderId) {
        return ApiResponse.ok(paymentGatewayService.getOrder(
                UUID.fromString(auth.getName()), orderId));
    }
}
