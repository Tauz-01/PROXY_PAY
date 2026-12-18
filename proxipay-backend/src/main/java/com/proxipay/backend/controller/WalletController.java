package com.proxipay.backend.controller;

import com.proxipay.backend.dto.AddMoneyRequest;
import com.proxipay.backend.dto.CardControlsRequest;
import com.proxipay.backend.dto.CardControlsResponse;
import com.proxipay.backend.dto.PageResponse;
import com.proxipay.backend.dto.TopUpResponse;
import com.proxipay.backend.dto.TransactionResponse;
import com.proxipay.backend.dto.WalletResponse;
import com.proxipay.backend.security.AppUserPrincipal;
import com.proxipay.backend.service.CardControlsService;
import com.proxipay.backend.service.WalletService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/wallet")
public class WalletController {

    private final WalletService walletService;
    private final CardControlsService cardControlsService;

    public WalletController(WalletService walletService, CardControlsService cardControlsService) {
        this.walletService = walletService;
        this.cardControlsService = cardControlsService;
    }

    @GetMapping
    public WalletResponse getWallet(@AuthenticationPrincipal AppUserPrincipal principal) {
        return walletService.getWallet(principal.getId());
    }

    @PostMapping
    public ResponseEntity<WalletResponse> createWallet(
            @AuthenticationPrincipal AppUserPrincipal principal
    ) {
        WalletService.CreationResult result = walletService.createWallet(principal.getId());
        return ResponseEntity
                .status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(result.wallet());
    }

    @PostMapping("/add-money")
    public TopUpResponse addMoney(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @Valid @RequestBody AddMoneyRequest request
    ) {
        return walletService.addMoney(principal.getId(), request);
    }

    @GetMapping("/controls")
    public CardControlsResponse getControls(@AuthenticationPrincipal AppUserPrincipal principal) {
        return cardControlsService.getControls(principal.getId());
    }

    @PutMapping("/controls")
    public CardControlsResponse updateControls(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @Valid @RequestBody CardControlsRequest request
    ) {
        return cardControlsService.updateControls(principal.getId(), request);
    }

    @GetMapping("/transactions")
    public PageResponse<TransactionResponse> getTransactions(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @RequestParam(required = false) String type,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable
    ) {
        return walletService.getTransactions(principal.getId(), type, pageable);
    }
}
