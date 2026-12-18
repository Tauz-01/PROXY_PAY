package com.proxipay.backend.controller;

import com.proxipay.backend.dto.CreateTapTokenRequest;
import com.proxipay.backend.dto.TapTokenResponse;
import com.proxipay.backend.security.AppUserPrincipal;
import com.proxipay.backend.service.TapTokenService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
public class TapTokenController {

    private final TapTokenService tapTokenService;

    public TapTokenController(TapTokenService tapTokenService) {
        this.tapTokenService = tapTokenService;
    }

    /**
     * Called by the authenticated Android app after biometric confirmation.
     * The returned token is single-use, short-lived and capped at maxAmount.
     */
    @PostMapping("/tap-tokens")
    public ResponseEntity<TapTokenResponse> createTapToken(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @Valid @RequestBody CreateTapTokenRequest request
    ) {
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(tapTokenService.create(principal.getId(), request));
    }
}
