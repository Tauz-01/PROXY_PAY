package com.proxipay.backend.controller;

import com.proxipay.backend.dto.TopUpConfirmRequest;
import com.proxipay.backend.dto.TopUpConfirmResponse;
import com.proxipay.backend.dto.TopUpCreateRequest;
import com.proxipay.backend.dto.TopUpCreateResponse;
import com.proxipay.backend.security.AppUserPrincipal;
import com.proxipay.backend.service.TopUpService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/topup")
public class TopUpController {

    private final TopUpService topUpService;

    public TopUpController(TopUpService topUpService) {
        this.topUpService = topUpService;
    }

    @PostMapping("/create")
    public TopUpCreateResponse create(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @Valid @RequestBody TopUpCreateRequest request
    ) {
        return topUpService.create(principal.getId(), request);
    }

    @PostMapping("/confirm")
    public TopUpConfirmResponse confirm(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @Valid @RequestBody TopUpConfirmRequest request
    ) {
        return topUpService.confirm(principal.getId(), request);
    }
}
