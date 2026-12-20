package com.proxipay.backend.service;

import com.proxipay.backend.dto.LinkNfcCardRequest;
import com.proxipay.backend.dto.NfcCardResponse;
import com.proxipay.backend.dto.TerminalCardRegisterRequest;
import com.proxipay.backend.dto.UpdateNfcCardRequest;
import com.proxipay.backend.entity.NfcCard;
import com.proxipay.backend.entity.PaymentAuthorization;
import com.proxipay.backend.entity.User;
import com.proxipay.backend.exception.BadRequestException;
import com.proxipay.backend.exception.ConflictException;
import com.proxipay.backend.exception.ResourceNotFoundException;
import com.proxipay.backend.exception.UnauthorizedException;
import com.proxipay.backend.repository.NfcCardRepository;
import com.proxipay.backend.repository.UserRepository;
import com.proxipay.backend.security.TerminalPrincipal;
import com.proxipay.backend.util.NfcUid;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class NfcCardService {

    private final NfcCardRepository nfcCardRepository;
    private final TapTokenService tapTokenService;
    private final UserRepository userRepository;

    public NfcCardService(
            NfcCardRepository nfcCardRepository,
            TapTokenService tapTokenService,
            UserRepository userRepository
    ) {
        this.nfcCardRepository = nfcCardRepository;
        this.tapTokenService = tapTokenService;
        this.userRepository = userRepository;
    }

    /**
     * Links an NFC card/tag UID to the authenticated customer's account from
     * the phone app. The phone reads the tag UID and submits it here; the card
     * then spends from that customer's shared wallet just like a card
     * registered at a terminal.
     *
     * <p>A UID can belong to only one account. Re-linking your own card is
     * idempotent and may update its label; linking a card owned by another
     * account is rejected without revealing the owner.</p>
     */
    @Transactional
    public NfcCardResponse linkFromPhone(UUID userId, LinkNfcCardRequest request) {
        String uid;
        try {
            uid = NfcUid.normalizeRequired(request.uid());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(ex.getMessage());
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User account not found"));

        Optional<NfcCard> existing = nfcCardRepository.findByCardUid(uid);
        if (existing.isPresent()) {
            NfcCard card = existing.get();
            if (!card.getOwner().getId().equals(userId)) {
                // Do not reveal which account owns the card.
                throw new ConflictException("This NFC card is already linked to another account");
            }
            if (request.label() != null && !request.label().isBlank()) {
                card.setLabel(normalizeLabel(request.label()));
                card = nfcCardRepository.saveAndFlush(card);
            }
            return toResponse(card, true);
        }

        NfcCard card = new NfcCard(user, uid, normalizeLabel(request.label()));
        card = nfcCardRepository.saveAndFlush(card);
        return toResponse(card, false);
    }

    /**
     * Moves a card to the authenticated account after the customer explicitly
     * confirms it in the app. Used when a card is still linked to an old
     * account (for example after changing phone number or reinstalling).
     *
     * <p>The customer proves possession by reading the card with the phone, and
     * the previous owner stops being able to use it immediately. Callers must
     * show a clear confirmation before invoking this, because it overrides the
     * one-account-per-card rule that {@link #linkFromPhone} enforces.</p>
     */
    @Transactional
    public NfcCardResponse claimFromPhone(UUID userId, LinkNfcCardRequest request) {
        String uid;
        try {
            uid = NfcUid.normalizeRequired(request.uid());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(ex.getMessage());
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User account not found"));

        NfcCard card = nfcCardRepository.findByCardUidForUpdate(uid)
                .orElse(null);
        if (card == null) {
            card = nfcCardRepository.saveAndFlush(
                    new NfcCard(user, uid, normalizeLabel(request.label())));
            return toResponse(card, false);
        }

        boolean moved = !card.getOwner().getId().equals(userId);
        if (moved) {
            card.setOwner(user);
        }
        if (request.label() != null && !request.label().isBlank()) {
            card.setLabel(normalizeLabel(request.label()));
        }
        card = nfcCardRepository.saveAndFlush(card);
        return toResponse(card, !moved);
    }

    /**
     * Registers a card only when the customer presented a valid single-use tap
     * token and the request came from an authenticated terminal. The UID is
     * stored as an opaque uppercase hex string; the reader model is irrelevant.
     */
    @Transactional
    public NfcCardResponse register(
            TerminalPrincipal terminal,
            TerminalCardRegisterRequest request
    ) {
        String uid;
        try {
            uid = NfcUid.normalizeRequired(request.nfcUid());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(ex.getMessage());
        }

        String rawToken = request.customerToken() == null
                ? ""
                : request.customerToken().trim();
        if (rawToken.isEmpty()) {
            throw new UnauthorizedException(
                    "A customer tap token is required to register an NFC card"
            );
        }

        PaymentAuthorization authorization;
        try {
            authorization = tapTokenService.validateAndLock(rawToken);
        } catch (PaymentAuthorizationException ex) {
            throw new UnauthorizedException(ex.getMessage());
        }

        if (authorization.getTerminalId() != null
                && !authorization.getTerminalId().equals(terminal.terminalId())) {
            throw new UnauthorizedException(
                    "This customer token is restricted to a different terminal"
            );
        }

        Optional<NfcCard> existing = nfcCardRepository.findByCardUid(uid);
        if (existing.isPresent()) {
            NfcCard card = existing.get();
            if (!card.getOwner().getId().equals(authorization.getUser().getId())) {
                // Do not reveal which account owns the card.
                throw new ConflictException("This NFC card is already registered");
            }
            if (request.label() != null && !request.label().isBlank()) {
                card.setLabel(normalizeLabel(request.label()));
                card = nfcCardRepository.saveAndFlush(card);
            }
            authorization.markUsed();
            return toResponse(card, true);
        }

        NfcCard card = new NfcCard(
                authorization.getUser(),
                uid,
                normalizeLabel(request.label())
        );
        card = nfcCardRepository.saveAndFlush(card);
        authorization.markUsed();
        return toResponse(card, false);
    }

    @Transactional(readOnly = true)
    public List<NfcCardResponse> list(UUID userId) {
        return nfcCardRepository.findByOwnerIdOrderByCreatedAtDesc(userId)
                .stream()
                .map(card -> toResponse(card, false))
                .toList();
    }

    @Transactional
    public NfcCardResponse update(UUID userId, UUID cardId, UpdateNfcCardRequest request) {
        if (request.active() == null && request.label() == null) {
            throw new BadRequestException("Provide at least one field to update (active or label)");
        }

        NfcCard card = nfcCardRepository.findByIdAndOwnerIdForUpdate(cardId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("NFC card not found"));

        if (request.active() != null) {
            card.setActive(request.active());
        }
        if (request.label() != null) {
            card.setLabel(normalizeLabel(request.label()));
        }

        nfcCardRepository.saveAndFlush(card);
        return toResponse(card, false);
    }

    @Transactional
    public void delete(UUID userId, UUID cardId) {
        NfcCard card = nfcCardRepository.findByIdAndOwnerIdForUpdate(cardId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("NFC card not found"));
        nfcCardRepository.delete(card);
        nfcCardRepository.flush();
    }

    /**
     * Called inside the terminal payment transaction. Locks the mapping row so
     * a concurrent disable/delete cannot race with an in-flight payment.
     *
     * @throws IllegalArgumentException when the supplied UID is not valid hex
     */
    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public Optional<NfcCard> findForPayment(String rawUid) {
        String uid = NfcUid.normalizeRequired(rawUid);
        return nfcCardRepository.findByCardUidForUpdate(uid);
    }

    private NfcCardResponse toResponse(NfcCard card, boolean alreadyRegistered) {
        return new NfcCardResponse(
                card.getId(),
                card.getCardUid(),
                card.getLabel(),
                card.isActive(),
                card.getCreatedAt(),
                card.getUpdatedAt(),
                card.getLastUsedAt(),
                alreadyRegistered
        );
    }

    private String normalizeLabel(String label) {
        if (label == null || label.isBlank()) {
            return null;
        }
        return label.trim();
    }
}
