package com.proxipay.backend.service;

import com.proxipay.backend.dto.CreateTapTokenRequest;
import com.proxipay.backend.dto.TapTokenResponse;
import com.proxipay.backend.entity.PaymentAuthorization;
import com.proxipay.backend.entity.User;
import com.proxipay.backend.exception.BadRequestException;
import com.proxipay.backend.exception.ResourceNotFoundException;
import com.proxipay.backend.repository.PaymentAuthorizationRepository;
import com.proxipay.backend.repository.UserRepository;
import com.proxipay.backend.util.SecureTokens;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;

@Service
public class TapTokenService {

    public static final BigDecimal MIN_AMOUNT = new BigDecimal("1.00");
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("10000.00");
    private static final int DEFAULT_TTL_SECONDS = 120;
    private static final int MIN_TTL_SECONDS = 30;
    private static final int MAX_TTL_SECONDS = 300;

    private final PaymentAuthorizationRepository authorizationRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public TapTokenService(
            PaymentAuthorizationRepository authorizationRepository,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder
    ) {
        this.authorizationRepository = authorizationRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public TapTokenResponse create(UUID userId, CreateTapTokenRequest request) {
        BigDecimal maxAmount = request.maxAmount().setScale(2, RoundingMode.HALF_UP);
        if (maxAmount.compareTo(MIN_AMOUNT) < 0 || maxAmount.compareTo(MAX_AMOUNT) > 0) {
            throw new BadRequestException("maxAmount must be between 1.00 and 10000.00");
        }

        int ttlSeconds = request.ttlSeconds() == null ? DEFAULT_TTL_SECONDS : request.ttlSeconds();
        if (ttlSeconds < MIN_TTL_SECONDS || ttlSeconds > MAX_TTL_SECONDS) {
            throw new BadRequestException("ttlSeconds must be between 30 and 300");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User account not found"));

        String terminalId = request.terminalId() == null || request.terminalId().isBlank()
                ? null
                : request.terminalId().trim();

        String secret = SecureTokens.randomToken();
        Instant expiresAt = Instant.now().plusSeconds(ttlSeconds);

        PaymentAuthorization authorization = new PaymentAuthorization(
                user,
                passwordEncoder.encode(secret),
                maxAmount,
                expiresAt,
                terminalId
        );
        authorization = authorizationRepository.saveAndFlush(authorization);

        String token = authorization.getId() + "." + secret;
        // Demo convenience: the terminal can pick this up automatically so the
        // user never has to copy/paste the token. Still single-use + short TTL.
        authorization.setRawToken(token);
        authorizationRepository.saveAndFlush(authorization);
        return new TapTokenResponse(
                token,
                "TapToken",
                expiresAt,
                ttlSeconds,
                maxAmount,
                terminalId,
                authorization.getCreatedAt()
        );
    }

    /**
     * Locks the authorization row for the duration of the terminal payment
     * transaction. This makes the token truly single-use even under concurrent
     * taps from two terminals.
     *
     * <p>Invalid/expired/used tokens are normal business declines reported in
     * the terminal response, so they must not mark the shared payment
     * transaction as rollback-only.</p>
     */
    @Transactional(noRollbackFor = PaymentAuthorizationException.class)
    public PaymentAuthorization validateAndLock(String rawToken) {
        ParsedToken parsed = parse(rawToken);
        PaymentAuthorization authorization = authorizationRepository
                .findByIdForUpdate(parsed.id())
                .orElseThrow(() -> new PaymentAuthorizationException(
                        "INVALID_CUSTOMER_TOKEN",
                        "Customer tap token is invalid"
                ));

        if (!passwordEncoder.matches(parsed.secret(), authorization.getTokenHash())) {
            throw new PaymentAuthorizationException(
                    "INVALID_CUSTOMER_TOKEN",
                    "Customer tap token is invalid"
            );
        }
        if (authorization.isUsed()) {
            throw new PaymentAuthorizationException(
                    "TOKEN_ALREADY_USED",
                    "Customer tap token has already been used"
            );
        }
        if (authorization.isExpired(Instant.now())) {
            throw new PaymentAuthorizationException(
                    "TOKEN_EXPIRED",
                    "Customer tap token has expired"
            );
        }
        return authorization;
    }

    private ParsedToken parse(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new PaymentAuthorizationException(
                    "INVALID_CUSTOMER_TOKEN",
                    "Customer tap token is required"
            );
        }
        int separator = rawToken.indexOf('.');
        if (separator <= 0 || separator == rawToken.length() - 1) {
            throw new PaymentAuthorizationException(
                    "INVALID_CUSTOMER_TOKEN",
                    "Customer tap token is invalid"
            );
        }
        try {
            UUID id = UUID.fromString(rawToken.substring(0, separator));
            String secret = rawToken.substring(separator + 1);
            return new ParsedToken(id, secret);
        } catch (IllegalArgumentException ex) {
            throw new PaymentAuthorizationException(
                    "INVALID_CUSTOMER_TOKEN",
                    "Customer tap token is invalid"
            );
        }
    }

    private record ParsedToken(UUID id, String secret) {
    }
}
