package com.proxipay.backend.service;

import com.proxipay.backend.dto.AuthResponse;
import com.proxipay.backend.dto.LoginRequest;
import com.proxipay.backend.dto.RegisterRequest;
import com.proxipay.backend.entity.User;
import com.proxipay.backend.entity.Wallet;
import com.proxipay.backend.exception.ConflictException;
import com.proxipay.backend.exception.ResourceNotFoundException;
import com.proxipay.backend.repository.UserRepository;
import com.proxipay.backend.repository.WalletRepository;
import com.proxipay.backend.security.AppUserPrincipal;
import com.proxipay.backend.security.JwtService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final WalletRepository walletRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;

    public AuthService(
            UserRepository userRepository,
            WalletRepository walletRepository,
            PasswordEncoder passwordEncoder,
            AuthenticationManager authenticationManager,
            JwtService jwtService
    ) {
        this.userRepository = userRepository;
        this.walletRepository = walletRepository;
        this.passwordEncoder = passwordEncoder;
        this.authenticationManager = authenticationManager;
        this.jwtService = jwtService;
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String phone = request.phone().trim();
        String name = request.name().trim();

        if (userRepository.existsByPhone(phone)) {
            throw new ConflictException("An account with this phone number already exists");
        }

        User user = new User(
                name,
                phone,
                request.age(),
                passwordEncoder.encode(request.password())
        );

        try {
            user = userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException ex) {
            throw new ConflictException("An account with this phone number already exists");
        }

        // Every registered user gets a wallet with an initial balance of 0.00.
        Wallet wallet = walletRepository.saveAndFlush(new Wallet(user));

        return authResponse(user, wallet);
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        String phone = request.phone().trim();
        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(phone, request.password())
        );

        AppUserPrincipal principal = (AppUserPrincipal) authentication.getPrincipal();
        User user = userRepository.findById(principal.getId())
                .orElseThrow(() -> new ResourceNotFoundException("User account not found"));

        Wallet wallet = walletRepository.findByUserId(user.getId())
                .orElseGet(() -> walletRepository.save(new Wallet(user)));

        return authResponse(user, wallet);
    }

    private AuthResponse authResponse(User user, Wallet wallet) {
        return new AuthResponse(
                jwtService.generateToken(user),
                "Bearer",
                jwtService.getExpirationSeconds(),
                ApiMapper.toUserResponse(user),
                ApiMapper.toWalletResponse(wallet)
        );
    }
}
