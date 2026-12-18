package com.proxipay.backend.service;

import com.proxipay.backend.dto.TerminalKeyRotationResponse;
import com.proxipay.backend.dto.TerminalRegisterRequest;
import com.proxipay.backend.dto.TerminalRegistrationResponse;
import com.proxipay.backend.dto.TerminalResponse;
import com.proxipay.backend.entity.Terminal;
import com.proxipay.backend.entity.TerminalStatus;
import com.proxipay.backend.entity.User;
import com.proxipay.backend.exception.ResourceNotFoundException;
import com.proxipay.backend.repository.TerminalRepository;
import com.proxipay.backend.repository.UserRepository;
import com.proxipay.backend.security.TerminalAuthenticationException;
import com.proxipay.backend.util.SecureTokens;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class TerminalService {

    private final TerminalRepository terminalRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public TerminalService(
            TerminalRepository terminalRepository,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder
    ) {
        this.terminalRepository = terminalRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public TerminalRegistrationResponse register(UUID ownerId, TerminalRegisterRequest request) {
        String name = request.name().trim();
        if (name.isBlank()) {
            throw new IllegalArgumentException("Terminal name cannot be blank");
        }
        User owner = userRepository.findById(ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("User account not found"));

        String apiKey = SecureTokens.randomToken();
        Terminal terminal = new Terminal(
                newTerminalId(),
                owner,
                name,
                normalizeLocation(request.location()),
                TerminalStatus.ACTIVE,
                passwordEncoder.encode(apiKey)
        );
        terminal = terminalRepository.saveAndFlush(terminal);

        return new TerminalRegistrationResponse(
                terminal.getTerminalId(),
                terminal.getName(),
                terminal.getLocation(),
                terminal.getStatus(),
                apiKey,
                terminal.getCreatedAt(),
                "Store this apiKey securely. It is shown only once and cannot be retrieved again."
        );
    }

    @Transactional(readOnly = true)
    public List<TerminalResponse> list(UUID ownerId) {
        return terminalRepository.findByOwnerIdOrderByCreatedAtDesc(ownerId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public TerminalResponse get(UUID ownerId, String terminalId) {
        return toResponse(findOwned(ownerId, terminalId));
    }

    @Transactional
    public TerminalResponse updateStatus(UUID ownerId, String terminalId, TerminalStatus status) {
        Terminal terminal = findOwned(ownerId, terminalId);
        terminal.setStatus(status);
        terminalRepository.saveAndFlush(terminal);
        return toResponse(terminal);
    }

    @Transactional
    public TerminalKeyRotationResponse rotateKey(UUID ownerId, String terminalId) {
        Terminal terminal = findOwned(ownerId, terminalId);
        String apiKey = SecureTokens.randomToken();
        terminal.setApiKeyHash(passwordEncoder.encode(apiKey));
        terminalRepository.saveAndFlush(terminal);

        return new TerminalKeyRotationResponse(
                terminal.getTerminalId(),
                apiKey,
                Instant.now(),
                "The previous apiKey is now invalid. Store the new key securely; it is shown only once."
        );
    }

    /**
     * Called by TerminalAuthenticationFilter for every ESP32 payment request.
     * Only the BCrypt hash is stored; the plaintext key never leaves the ESP32
     * and the registration response.
     */
    @Transactional(readOnly = true)
    public Terminal authenticate(String terminalId, String apiKey) {
        if (terminalId == null || terminalId.isBlank() || apiKey == null || apiKey.isBlank()) {
            throw new TerminalAuthenticationException(
                    "TERMINAL_CREDENTIALS_REQUIRED",
                    "X-Terminal-Id and X-Terminal-Key headers are required"
            );
        }

        Terminal terminal = terminalRepository.findByTerminalId(terminalId.trim())
                .orElseThrow(() -> new TerminalAuthenticationException(
                        "INVALID_TERMINAL_CREDENTIALS",
                        "Invalid terminal ID or terminal key"
                ));

        if (!passwordEncoder.matches(apiKey, terminal.getApiKeyHash())) {
            throw new TerminalAuthenticationException(
                    "INVALID_TERMINAL_CREDENTIALS",
                    "Invalid terminal ID or terminal key"
            );
        }
        if (terminal.getStatus() != TerminalStatus.ACTIVE) {
            throw new TerminalAuthenticationException(
                    "INACTIVE_TERMINAL",
                    "This terminal is inactive"
            );
        }
        return terminal;
    }

    private Terminal findOwned(UUID ownerId, String terminalId) {
        return terminalRepository.findByTerminalIdAndOwnerId(terminalId, ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("Terminal not found"));
    }

    private TerminalResponse toResponse(Terminal terminal) {
        return new TerminalResponse(
                terminal.getTerminalId(),
                terminal.getName(),
                terminal.getLocation(),
                terminal.getStatus(),
                terminal.getCreatedAt(),
                terminal.getUpdatedAt()
        );
    }

    private String newTerminalId() {
        for (int attempt = 0; attempt < 10; attempt++) {
            String random = UUID.randomUUID().toString()
                    .replace("-", "")
                    .substring(0, 12)
                    .toUpperCase(Locale.ROOT);
            String terminalId = "TML-" + random;
            if (!terminalRepository.existsByTerminalId(terminalId)) {
                return terminalId;
            }
        }
        throw new IllegalStateException("Could not generate a unique terminal ID");
    }

    private String normalizeLocation(String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        return location.trim();
    }
}
