package com.proxipay.backend.controller;

import com.proxipay.backend.dto.NfcCardResponse;
import com.proxipay.backend.dto.TerminalCardRegisterRequest;
import com.proxipay.backend.security.TerminalPrincipal;
import com.proxipay.backend.service.NfcCardService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Terminal-authenticated card registration. The terminal identity comes from
 * X-Terminal-Id/X-Terminal-Key, never from the JSON body.
 */
@RestController
@RequestMapping("/api/terminal/cards")
public class TerminalCardController {

    private final NfcCardService nfcCardService;

    public TerminalCardController(NfcCardService nfcCardService) {
        this.nfcCardService = nfcCardService;
    }

    @PostMapping
    public ResponseEntity<NfcCardResponse> register(
            @AuthenticationPrincipal TerminalPrincipal principal,
            @Valid @RequestBody TerminalCardRegisterRequest request
    ) {
        return ResponseEntity.ok(nfcCardService.register(principal, request));
    }
}
