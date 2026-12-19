package com.proxipay.backend.controller;

import com.proxipay.backend.dto.GooptionPaymentRequest;
import com.proxipay.backend.dto.GooptionPaymentResponse;
import com.proxipay.backend.security.AppUserPrincipal;
import com.proxipay.backend.service.GooptionPaymentService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer JWT endpoint used by the Android app after a Gooption NFC card/tag
 * is tapped on the phone. Debits the signed-in customer's wallet atomically.
 */
@RestController
@RequestMapping("/api/payments/gooption")
public class GooptionPaymentController {

    private final GooptionPaymentService gooptionPaymentService;

    public GooptionPaymentController(GooptionPaymentService gooptionPaymentService) {
        this.gooptionPaymentService = gooptionPaymentService;
    }

    @PostMapping
    public GooptionPaymentResponse pay(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @Valid @RequestBody GooptionPaymentRequest request
    ) {
        return gooptionPaymentService.pay(principal.getId(), request);
    }
}
