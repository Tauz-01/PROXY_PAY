package com.proxipay.backend.controller;

import com.proxipay.backend.dto.TerminalKeyRotationResponse;
import com.proxipay.backend.dto.TerminalRegisterRequest;
import com.proxipay.backend.dto.TerminalRegistrationResponse;
import com.proxipay.backend.dto.TerminalResponse;
import com.proxipay.backend.dto.TerminalStatusUpdateRequest;
import com.proxipay.backend.security.AppUserPrincipal;
import com.proxipay.backend.service.TerminalService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/terminals")
public class TerminalController {

    private final TerminalService terminalService;

    public TerminalController(TerminalService terminalService) {
        this.terminalService = terminalService;
    }

    @PostMapping
    public ResponseEntity<TerminalRegistrationResponse> register(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @Valid @RequestBody TerminalRegisterRequest request
    ) {
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(terminalService.register(principal.getId(), request));
    }

    @GetMapping
    public List<TerminalResponse> list(@AuthenticationPrincipal AppUserPrincipal principal) {
        return terminalService.list(principal.getId());
    }

    @GetMapping("/{terminalId}")
    public TerminalResponse get(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @PathVariable String terminalId
    ) {
        return terminalService.get(principal.getId(), terminalId);
    }

    @PatchMapping("/{terminalId}/status")
    public TerminalResponse updateStatus(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @PathVariable String terminalId,
            @Valid @RequestBody TerminalStatusUpdateRequest request
    ) {
        return terminalService.updateStatus(principal.getId(), terminalId, request.status());
    }

    @PostMapping("/{terminalId}/rotate-key")
    public TerminalKeyRotationResponse rotateKey(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @PathVariable String terminalId
    ) {
        return terminalService.rotateKey(principal.getId(), terminalId);
    }
}
