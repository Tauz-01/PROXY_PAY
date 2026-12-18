package com.proxipay.backend.service;

import com.proxipay.backend.dto.UpdateProfileRequest;
import com.proxipay.backend.dto.UserResponse;
import com.proxipay.backend.entity.User;
import com.proxipay.backend.exception.BadRequestException;
import com.proxipay.backend.exception.ResourceNotFoundException;
import com.proxipay.backend.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class ProfileService {

    private final UserRepository userRepository;

    public ProfileService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public UserResponse getProfile(UUID userId) {
        return ApiMapper.toUserResponse(findUser(userId));
    }

    @Transactional
    public UserResponse updateProfile(UUID userId, UpdateProfileRequest request) {
        if (request.name() == null && request.age() == null) {
            throw new BadRequestException("Provide at least one field to update (name or age)");
        }

        User user = findUser(userId);

        if (request.name() != null) {
            String name = request.name().trim();
            if (name.isBlank()) {
                throw new BadRequestException("Name cannot be blank");
            }
            user.setName(name);
        }
        if (request.age() != null) {
            user.setAge(request.age());
        }

        return ApiMapper.toUserResponse(user);
    }

    private User findUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User account not found"));
    }
}
