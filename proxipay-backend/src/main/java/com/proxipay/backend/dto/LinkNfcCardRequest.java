package com.proxipay.backend.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Links an NFC card/tag UID to the authenticated customer's account directly
 * from the phone app (the phone reads the tag UID and submits it here).
 * The card spends from the same ProxiPay wallet as every other card/tag owned
 * by that customer.
 */
public record LinkNfcCardRequest(
        @JsonAlias({"nfcUid", "cardUid", "card_uid", "nfc_uid"})
        @NotBlank(message = "uid is required")
        @Size(max = 64, message = "uid must be at most 64 characters")
        String uid,

        @Size(max = 80, message = "label must be at most 80 characters")
        String label
) {
}
