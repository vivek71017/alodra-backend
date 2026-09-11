package com.alodra.controller;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.UUID;

import com.alodra.dto.PaymentDto;
import com.alodra.service.PaymentService;
import com.alodra.config.SecurityConfig;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;

    @PostMapping("/orders/{id}/razorpay-order")
    public PaymentDto.RazorpayOrderResponse createRazorpayOrder(Authentication authentication, @PathVariable UUID id) {
        UUID userId = UUID.fromString((String) authentication.getPrincipal());
        return paymentService.createRazorpayOrder(userId, id);
    }

    /**
     * Razorpay calls this directly, authenticated via X-Razorpay-Signature rather than a
     * JWT — see SecurityConfig's permitAll for this path and PaymentService.handleRazorpayWebhook
     * for the signature check.
     */
    @PostMapping("/payments/razorpay/webhook")
    public ResponseEntity<Void> razorpayWebhook(HttpServletRequest request,
                                                 @RequestHeader("X-Razorpay-Signature") String signature) throws IOException {
        String payload = new String(request.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        paymentService.handleRazorpayWebhook(payload, signature);
        return ResponseEntity.ok().build();
    }
}
