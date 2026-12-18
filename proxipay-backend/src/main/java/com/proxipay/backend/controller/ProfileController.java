package com.proxipay.backend.controller;

import com.proxipay.backend.dto.UpdateProfileRequest;
import com.proxipay.backend.dto.UserResponse;
import com.proxipay.backend.security.AppUserPrincipal;
import com.proxipay.backend.service.ProfileService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/profile")
public class ProfileController {

    private final ProfileService profileService;

    public ProfileController(ProfileService profileService) {
        this.profileService = profileService;
    }

    @GetMapping
    public UserResponse getProfile(@AuthenticationPrincipal AppUserPrincipal principal) {
        return profileService.getProfile(principal.getId());
    }

    @PutMapping
    public UserResponse updateProfile(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @Valid @RequestBody UpdateProfileRequest request
    ) {
        return profileService.updateProfile(principal.getId(), request);
    }
}
