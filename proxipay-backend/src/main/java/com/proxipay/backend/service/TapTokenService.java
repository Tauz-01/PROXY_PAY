package com.proxipay.backend.service;

import com.proxipay.backend.dto.CreateTapTokenRequest;
import com.proxipay.backend.dto.TapTokenResponse;
import com.proxipay.backend.entity.PaymentAuthorization;
import com.proxipay.backend.entity.User;
import com.proxipay.backend.exception.BadRequestException;
import com.proxipay.backend.exception.ResourceNotFoundException;
import com.proxipay.backend.repository.PaymentAuthorizationRepository;
import com.proxipay.backend.repository.UserRepository;
import com.proxipay.backend.util.Hashing;
import com.proxipay.backend.util.SecureTokens;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;

/**
 * Issues and validates short-lived, single-use tap authorizations.
 *
 * <p>Authorization guarantees kept by this service:
 * <ul>
 *   <li>The secret is 256 bits from {@code SecureRandom}; only its SHA-256 hash
 *       is stored, never the secret itself.</li>
 *   <li>The row is locked with {@code SELECT ... FOR UPDATE} during
 *       validation, so two terminals cannot spend the same token.</li>
 *   <li>A token is rejected if already used or past its TTL.</li>
 *   <li>The token carries a max amount and an optional terminal binding,
 *       enforced by the payment service.</li>
 * </ul>
 * SHA-256 is appropriate here because the input is a high-entropy random
 * secret, not a low-entropy user password: there is nothing to brute-force.
 * bcrypt's key stretching only added latency to every tap.
 */
@Service
public class TapTokenService {

    public static final BigDecimal MIN_AMOUNT = new BigDecimal("1.00");
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("10000.00");
    private static final int DEFAULT_TTL_SECONDS = 120;
    private static final int MIN_TTL_SECONDS = 30;
    private static final int MAX_TTL_SECONDS = 300;

    private final PaymentAuthorizationRepository authorizationRepository;
    private final UserRepository userRepository;

    public TapTokenService(
            PaymentAuthorizationRepository authorizationRepository,
            UserRepository userRepository
    ) {
        this.authorizationRepository = authorizationRepository;
        this.userRepository = userRepository;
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
                // The secret is 256 bits from SecureRandom, not a user password,
                // so a fast one-way hash is enough; bcrypt stretching only added
                // tap latency. Lookup is by id, and the hash is compared in
                // constant time (see validateAndLock).
                Hashing.sha256Hex(secret),
                maxAmount,
                expiresAt,
                terminalId
        );
        authorization = authorizationRepository.saveAndFlush(authorization);

        String token = authorization.getId() + "." + secret;
        // Demo convenience: the terminal can pick this up automatically so the
        // user never has to copy/paste the token. Still single-use + short TTL.
        //
        // Offline-prepared tokens deliberately skip this: the pending-token
        // poll only returns rows with a rawToken, so a token cached on the
        // phone stays invisible to the terminal until the customer confirms
        // and the phone hands it over over BLE.
        if (!Boolean.TRUE.equals(request.offline())) {
            authorization.setRawToken(token);
        }
        // The entity is managed inside this transaction, so dirty checking
        // persists rawToken on commit. A second saveAndFlush would only add a
        // database round trip to the arming latency.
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

        if (!constantTimeEquals(
                Hashing.sha256Hex(parsed.secret()),
                authorization.getTokenHash())) {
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

    /**
     * Compares the expected and stored hashes without leaking how many leading
     * characters matched. Both values are fixed-length SHA-256 hex strings.
     */
    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII)
        );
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
