package com.proxipay.backend.controller;

import com.proxipay.backend.dto.LinkNfcCardRequest;
import com.proxipay.backend.dto.NfcCardResponse;
import com.proxipay.backend.dto.UpdateNfcCardRequest;
import com.proxipay.backend.security.AppUserPrincipal;
import com.proxipay.backend.service.NfcCardService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Customer-facing management of registered NFC cards. Every operation is
 * scoped to the authenticated user's own cards.
 */
@RestController
@RequestMapping("/api/cards")
public class NfcCardController {

    private final NfcCardService nfcCardService;

    public NfcCardController(NfcCardService nfcCardService) {
        this.nfcCardService = nfcCardService;
    }

    @GetMapping
    public List<NfcCardResponse> list(@AuthenticationPrincipal AppUserPrincipal principal) {
        return nfcCardService.list(principal.getId());
    }

    /**
     * Links an NFC card/tag scanned by the phone to the signed-in customer's
     * account. The card then pays from that customer's shared wallet.
     */
    @PostMapping("/link")
    public NfcCardResponse link(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @Valid @RequestBody LinkNfcCardRequest request
    ) {
        return nfcCardService.linkFromPhone(principal.getId(), request);
    }

    /**
     * Explicitly moves a card that is linked to another account to the
     * signed-in customer. The app must warn and confirm before calling this.
     */
    @PostMapping("/claim")
    public NfcCardResponse claim(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @Valid @RequestBody LinkNfcCardRequest request
    ) {
        return nfcCardService.claimFromPhone(principal.getId(), request);
    }

    @PatchMapping("/{cardId}")
    public NfcCardResponse update(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @PathVariable UUID cardId,
            @Valid @RequestBody UpdateNfcCardRequest request
    ) {
        return nfcCardService.update(principal.getId(), cardId, request);
    }

    @DeleteMapping("/{cardId}")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @PathVariable UUID cardId
    ) {
        nfcCardService.delete(principal.getId(), cardId);
        return ResponseEntity.noContent().build();
    }
}
