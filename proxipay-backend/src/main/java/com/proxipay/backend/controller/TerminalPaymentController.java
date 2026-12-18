package com.proxipay.backend.controller;

import com.proxipay.backend.dto.PendingTapTokenResponse;
import com.proxipay.backend.dto.TerminalPaymentRequest;
import com.proxipay.backend.dto.TerminalPaymentResponse;
import com.proxipay.backend.security.TerminalAuthenticationFilter;
import com.proxipay.backend.security.TerminalPrincipal;
import com.proxipay.backend.service.TerminalPaymentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/terminal")
public class TerminalPaymentController {

    private final TerminalPaymentService terminalPaymentService;

    public TerminalPaymentController(TerminalPaymentService terminalPaymentService) {
        this.terminalPaymentService = terminalPaymentService;
    }

    /**
     * ESP32 calls this endpoint with X-Terminal-Id and X-Terminal-Key headers.
     * The customer proof is the single-use customerToken in the JSON body, never
     * the NFC UID alone.
     */
    @PostMapping("/payments")
    public ResponseEntity<TerminalPaymentResponse> pay(
            @AuthenticationPrincipal TerminalPrincipal principal,
            @Valid @RequestBody TerminalPaymentRequest request
    ) {
        // Business outcomes (SUCCESS, INSUFFICIENT_BALANCE, DUPLICATE, ...)
        // are always 200 so the ESP32 can parse and display the JSON status.
        return ResponseEntity.ok(terminalPaymentService.process(principal, request));
    }

    /**
     * Demo pickup endpoint: after the customer confirms with fingerprint, the
     * terminal polls for the pending tap authorization instead of requiring
     * the token to be pasted over serial. Returns 204 when nothing is armed.
     */
    @GetMapping("/pending-tap-token")
    public ResponseEntity<PendingTapTokenResponse> pendingTapToken(
            @AuthenticationPrincipal TerminalPrincipal principal
    ) {
        return terminalPaymentService.latestPendingTapToken(principal)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<TerminalPaymentResponse> handleValidation(
            MethodArgumentNotValidException ex,
            HttpServletRequest request
    ) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(DefaultMessageSourceResolvable::getDefaultMessage)
                .orElse("Invalid terminal payment request");
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(TerminalPaymentResponse.failed(
                        request.getHeader(TerminalAuthenticationFilter.TERMINAL_ID_HEADER),
                        "VALIDATION_ERROR",
                        message
                ));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<TerminalPaymentResponse> handleUnreadable(
            HttpMessageNotReadableException ex,
            HttpServletRequest request
    ) {
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(TerminalPaymentResponse.failed(
                        request.getHeader(TerminalAuthenticationFilter.TERMINAL_ID_HEADER),
                        "VALIDATION_ERROR",
                        "Malformed terminal payment JSON request"
                ));
    }
}
