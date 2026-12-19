package com.proxipay.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.proxipay.backend.entity.Terminal;
import com.proxipay.backend.repository.NfcCardRepository;
import com.proxipay.backend.repository.PaymentAuthorizationRepository;
import com.proxipay.backend.repository.TerminalRepository;
import com.proxipay.backend.repository.UserRepository;
import com.proxipay.backend.repository.WalletRepository;
import com.proxipay.backend.repository.WalletTransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end tests for the Phase 2 ESP32/NFC terminal APIs.
 *
 * <p>The NFC UID is only an audit hint. Every payment must present a
 * single-use customer tap token issued to an authenticated user.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TerminalPaymentIntegrationTest {

    private static final String TERMINAL_ID_HEADER = "X-Terminal-Id";
    private static final String TERMINAL_KEY_HEADER = "X-Terminal-Key";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WalletTransactionRepository transactionRepository;

    @Autowired
    private PaymentAuthorizationRepository paymentAuthorizationRepository;

    @Autowired
    private NfcCardRepository nfcCardRepository;

    @Autowired
    private TerminalRepository terminalRepository;

    @Autowired
    private WalletRepository walletRepository;

    @Autowired
    private UserRepository userRepository;

    @BeforeEach
    void cleanDatabase() {
        transactionRepository.deleteAll();
        paymentAuthorizationRepository.deleteAll();
        nfcCardRepository.deleteAll();
        terminalRepository.deleteAll();
        walletRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void successfulTerminalPaymentDebitsOnceAndAppearsInCustomerHistory() throws Exception {
        String userToken = register("Ravi Kumar", "9876543210").path("token").asText();
        topUp(userToken, "500.00", "seed-success");

        JsonNode registration = registerTerminal(userToken, "Cafe Counter");
        String terminalId = registration.path("terminalId").asText();
        String apiKey = registration.path("apiKey").asText();

        assertThat(terminalId).startsWith("TML-");
        assertThat(apiKey).hasSizeGreaterThan(30);
        assertThat(registration.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(registration.path("message").asText()).contains("only once");

        Terminal stored = terminalRepository.findByTerminalId(terminalId).orElseThrow();
        assertThat(stored.getApiKeyHash())
                .isNotEqualTo(apiKey)
                .startsWith("$2");

        String tapToken = createTapToken(userToken, "500.00", terminalId)
                .path("token").asText();
        assertThat(tapToken).contains(".");

        JsonNode payment = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "ORDER-1001",
                "amount", new BigDecimal("200.00"),
                "customerToken", tapToken,
                "nfcUid", "04A1B2C3D4E5"
        ), 200);

        assertThat(payment.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(payment.path("reason").asText()).isEqualTo("PAYMENT_SUCCESS");
        assertThat(payment.path("duplicate").asBoolean()).isFalse();
        assertThat(payment.path("amount").decimalValue())
                .isEqualByComparingTo(new BigDecimal("200.00"));
        assertThat(payment.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("300.00"));
        assertThat(payment.path("transactionReference").asText()).startsWith("TXN-");
        assertThat(payment.path("terminalId").asText()).isEqualTo(terminalId);
        assertThat(payment.path("terminalName").asText()).isEqualTo("Cafe Counter");
        assertThat(payment.path("displayMessage").asText()).contains("PAYMENT OK");
        assertThat(payment.path("announceMessage").asText()).contains("200.00");

        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("300.00"));

        JsonNode history = getJson("/api/wallet/transactions", userToken, 200);
        assertThat(history.path("totalItems").asLong()).isEqualTo(2);
        JsonNode paymentItem = findItem(history.path("items"), "PAY");
        assertThat(paymentItem.path("title").asText()).isEqualTo("Payment to Merchant");
        assertThat(paymentItem.path("sub").asText()).isEqualTo("Cafe Counter");
        assertThat(paymentItem.path("provider").asText()).isEqualTo("TERMINAL_NFC");
        assertThat(paymentItem.path("providerDisplayName").asText()).isEqualTo("NFC Terminal");
        assertThat(paymentItem.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(paymentItem.path("amount").decimalValue())
                .isEqualByComparingTo(new BigDecimal("200.00"));
        assertThat(paymentItem.path("balanceAfter").decimalValue())
                .isEqualByComparingTo(new BigDecimal("300.00"));
        assertThat(paymentItem.path("terminalId").asText()).isEqualTo(terminalId);
        assertThat(paymentItem.path("terminalName").asText()).isEqualTo("Cafe Counter");
        assertThat(paymentItem.path("paymentReference").asText()).isEqualTo("ORDER-1001");

        // The same tap token can never be used twice, even for another order.
        JsonNode reused = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "ORDER-1002",
                "amount", new BigDecimal("50.00"),
                "customerToken", tapToken
        ), 200);
        // ORDER-1002 is new, so the reused token is what gets rejected.
        assertThat(reused.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(reused.path("reason").asText()).isEqualTo("TOKEN_ALREADY_USED");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("300.00"));
    }

    @Test
    void unregisteredOrInvalidNfcUidCannotAuthorizeAPayment() throws Exception {
        String userToken = register("Ravi Kumar", "9876543210").path("token").asText();
        topUp(userToken, "500.00", "seed-nfc-only");
        JsonNode registration = registerTerminal(userToken, "Metro Gate");
        String terminalId = registration.path("terminalId").asText();
        String apiKey = registration.path("apiKey").asText();

        JsonNode response = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "UID-ONLY-1",
                "amount", new BigDecimal("100.00"),
                "nfcUid", "04A1B2C3D4E5"
        ), 200);

        assertThat(response.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(response.path("reason").asText()).isEqualTo("CARD_NOT_REGISTERED");
        assertThat(response.path("message").asText()).contains("not registered");
        assertThat(response.path("transactionId").isNull()).isTrue();

        JsonNode garbage = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "BAD-TOKEN-1",
                "amount", new BigDecimal("100.00"),
                "customerToken", "not-a-real-token"
        ), 200);
        assertThat(garbage.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(garbage.path("reason").asText()).isEqualTo("INVALID_CUSTOMER_TOKEN");

        JsonNode missingBoth = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "NO-AUTH-1",
                "amount", new BigDecimal("100.00")
        ), 200);
        assertThat(missingBoth.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(missingBoth.path("reason").asText()).isEqualTo("CUSTOMER_AUTH_REQUIRED");

        JsonNode invalidUid = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "BAD-UID-1",
                "amount", new BigDecimal("100.00"),
                "nfcUid", "MANUAL"
        ), 200);
        assertThat(invalidUid.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(invalidUid.path("reason").asText()).isEqualTo("INVALID_NFC_UID");

        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("500.00"));
        assertThat(transactionRepository.count()).isEqualTo(1);
    }

    @Test
    void registeredNfcCardPaysAndDuplicateProtectionStillApplies() throws Exception {
        String userToken = register("Ravi Kumar", "9876543210").path("token").asText();
        topUp(userToken, "500.00", "seed-card-payment");
        JsonNode registration = registerTerminal(userToken, "Cafe Counter");
        String terminalId = registration.path("terminalId").asText();
        String apiKey = registration.path("apiKey").asText();

        String registrationToken = createTapToken(userToken, "500.00", terminalId)
                .path("token").asText();
        JsonNode card = terminalPost("/api/terminal/cards", terminalId, apiKey, Map.of(
                "customerToken", registrationToken,
                "nfcUid", "6caeb4e3",
                "label", "Blue MIFARE card"
        ), 200);
        assertThat(card.path("uid").asText()).isEqualTo("6CAEB4E3");
        assertThat(card.path("active").asBoolean()).isTrue();
        assertThat(card.path("alreadyRegistered").asBoolean()).isFalse();
        assertThat(card.path("id").asText()).isNotBlank();

        // UID-only payment on a registered, active card. Lowercase input is
        // normalised by the backend.
        JsonNode payment = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "CARD-PAY-1",
                "amount", new BigDecimal("200.00"),
                "nfcUid", "6caeb4e3"
        ), 200);
        assertThat(payment.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(payment.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("300.00"));
        // The terminal uses the card label set in the phone app as the payee name.
        assertThat(payment.path("terminalName").asText()).isEqualTo("Blue MIFARE card");
        assertThat(payment.path("displayMessage").asText()).contains("Blue MIFARE card");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("300.00"));

        // Same payment reference is still rejected without a second debit.
        JsonNode duplicate = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "CARD-PAY-1",
                "amount", new BigDecimal("200.00"),
                "nfcUid", "6CAEB4E3"
        ), 200);
        assertThat(duplicate.path("status").asText()).isEqualTo("DUPLICATE");
        assertThat(duplicate.path("reason").asText()).isEqualTo("DUPLICATE_REFERENCE");
        assertThat(duplicate.path("duplicate").asBoolean()).isTrue();
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("300.00"));

        // The existing customer-token flow is unchanged and still wins when a
        // token is supplied, even if an nfcUid is also present.
        String tapToken = createTapToken(userToken, "100.00", terminalId)
                .path("token").asText();
        JsonNode tokenPayment = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "TOKEN-STILL-WORKS-1",
                "amount", new BigDecimal("50.00"),
                "customerToken", tapToken,
                "nfcUid", "6CAEB4E3"
        ), 200);
        assertThat(tokenPayment.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(tokenPayment.path("terminalName").asText()).isEqualTo("Blue MIFARE card");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("250.00"));

        JsonNode cards = getJson("/api/cards", userToken, 200);
        assertThat(cards).hasSize(1);
        assertThat(cards.get(0).path("uid").asText()).isEqualTo("6CAEB4E3");
        assertThat(cards.get(0).path("lastUsedAt").isNull()).isFalse();
    }

    @Test
    void cardRegistrationRequiresCustomerTokenTerminalBindingAndUnclaimedUid() throws Exception {
        String ownerToken = register("Ravi Kumar", "9876543210").path("token").asText();
        String otherToken = register("Sita Sharma", "9876543211").path("token").asText();
        JsonNode cafe = registerTerminal(ownerToken, "Cafe Counter");
        JsonNode gate = registerTerminal(ownerToken, "Metro Gate");
        String cafeId = cafe.path("terminalId").asText();
        String cafeKey = cafe.path("apiKey").asText();
        String gateId = gate.path("terminalId").asText();
        String gateKey = gate.path("apiKey").asText();

        // A token restricted to another terminal cannot register a card.
        String gateBoundToken = createTapToken(ownerToken, "500.00", gateId)
                .path("token").asText();
        JsonNode wrongTerminal = terminalPost("/api/terminal/cards", cafeId, cafeKey, Map.of(
                "customerToken", gateBoundToken,
                "nfcUid", "A1B2C3D4"
        ), 401);
        assertThat(wrongTerminal.path("message").asText()).contains("different terminal");

        // The same still-unused token works at the bound terminal.
        JsonNode card = terminalPost("/api/terminal/cards", gateId, gateKey, Map.of(
                "customerToken", gateBoundToken,
                "nfcUid", "A1B2C3D4",
                "label", "Gate card"
        ), 200);
        String cardId = card.path("id").asText();
        assertThat(card.path("uid").asText()).isEqualTo("A1B2C3D4");

        // Re-registering the same card for the same customer is idempotent and
        // consumes the new token.
        String secondToken = createTapToken(ownerToken, "500.00", gateId)
                .path("token").asText();
        JsonNode again = terminalPost("/api/terminal/cards", gateId, gateKey, Map.of(
                "customerToken", secondToken,
                "nfcUid", "a1b2c3d4",
                "label", "Updated Gate Card Label"
        ), 200);
        assertThat(again.path("alreadyRegistered").asBoolean()).isTrue();
        assertThat(again.path("id").asText()).isEqualTo(cardId);
        assertThat(again.path("label").asText()).isEqualTo("Updated Gate Card Label");

        // Another customer cannot claim an already-registered UID.
        String otherRegToken = createTapToken(otherToken, "500.00", gateId)
                .path("token").asText();
        JsonNode conflict = terminalPost("/api/terminal/cards", gateId, gateKey, Map.of(
                "customerToken", otherRegToken,
                "nfcUid", "A1B2C3D4"
        ), 409);
        assertThat(conflict.path("message").asText()).contains("already registered");

        // Invalid token and invalid UID are rejected.
        terminalPost("/api/terminal/cards", gateId, gateKey, Map.of(
                "customerToken", "not-a-real-token",
                "nfcUid", "A1B2C3D5"
        ), 401);
        String invalidUidToken = createTapToken(ownerToken, "500.00", gateId)
                .path("token").asText();
        terminalPost("/api/terminal/cards", gateId, gateKey, Map.of(
                "customerToken", invalidUidToken,
                "nfcUid", "NOT-HEX"
        ), 400);

        // Customer card management is owner-scoped.
        JsonNode ownerCards = getJson("/api/cards", ownerToken, 200);
        assertThat(ownerCards).hasSize(1);
        JsonNode otherCards = getJson("/api/cards", otherToken, 200);
        assertThat(otherCards).isEmpty();
        patchJson("/api/cards/" + cardId, Map.of("active", false), otherToken, 404);
    }

    @Test
    void disabledOrDeletedNfcCardIsRejected() throws Exception {
        String userToken = register("Ravi Kumar", "9876543210").path("token").asText();
        topUp(userToken, "500.00", "seed-card-control");
        JsonNode registration = registerTerminal(userToken, "Cafe Counter");
        String terminalId = registration.path("terminalId").asText();
        String apiKey = registration.path("apiKey").asText();

        String registrationToken = createTapToken(userToken, "500.00", terminalId)
                .path("token").asText();
        JsonNode card = terminalPost("/api/terminal/cards", terminalId, apiKey, Map.of(
                "customerToken", registrationToken,
                "nfcUid", "6CAEB4E3"
        ), 200);
        String cardId = card.path("id").asText();

        JsonNode disabled = patchJson(
                "/api/cards/" + cardId,
                Map.of("active", false),
                userToken,
                200
        );
        assertThat(disabled.path("active").asBoolean()).isFalse();

        JsonNode rejected = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "DISABLED-1",
                "amount", new BigDecimal("50.00"),
                "nfcUid", "6CAEB4E3"
        ), 200);
        assertThat(rejected.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(rejected.path("reason").asText()).isEqualTo("CARD_DISABLED");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("500.00"));

        patchJson("/api/cards/" + cardId, Map.of("active", true), userToken, 200);
        JsonNode enabledPayment = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "ENABLED-1",
                "amount", new BigDecimal("50.00"),
                "nfcUid", "6CAEB4E3"
        ), 200);
        assertThat(enabledPayment.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("450.00"));

        mockMvc.perform(
                        delete("/api/cards/" + cardId)
                                .header("Authorization", "Bearer " + userToken)
                )
                .andExpect(status().isNoContent());

        JsonNode deleted = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "DELETED-1",
                "amount", new BigDecimal("50.00"),
                "nfcUid", "6CAEB4E3"
        ), 200);
        assertThat(deleted.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(deleted.path("reason").asText()).isEqualTo("CARD_NOT_REGISTERED");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("450.00"));
    }

    @Test
    void insufficientBalanceDoesNotDebitAndTheTokenCanBeRetried() throws Exception {
        String userToken = register("Ravi Kumar", "9876543210").path("token").asText();
        JsonNode registration = registerTerminal(userToken, "Tea Stall");
        String terminalId = registration.path("terminalId").asText();
        String apiKey = registration.path("apiKey").asText();
        String tapToken = createTapToken(userToken, "100.00", terminalId)
                .path("token").asText();

        JsonNode declined = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "TEA-1",
                "amount", new BigDecimal("100.00"),
                "customerToken", tapToken
        ), 200);

        assertThat(declined.path("status").asText()).isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(declined.path("reason").asText()).isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(declined.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("0.00"));
        assertThat(declined.path("displayMessage").asText()).contains("LOW BALANCE");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("0.00"));
        assertThat(transactionRepository.count()).isZero();

        topUp(userToken, "100.00", "seed-retry");

        JsonNode retried = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "TEA-1",
                "amount", new BigDecimal("100.00"),
                "customerToken", tapToken
        ), 200);

        assertThat(retried.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("0.00"));
    }

    @Test
    void duplicatePaymentReferenceIsReportedWithoutASecondDebit() throws Exception {
        String userToken = register("Ravi Kumar", "9876543210").path("token").asText();
        topUp(userToken, "500.00", "seed-duplicate");
        JsonNode registration = registerTerminal(userToken, "Bakery");
        String terminalId = registration.path("terminalId").asText();
        String apiKey = registration.path("apiKey").asText();

        String firstToken = createTapToken(userToken, "500.00", terminalId)
                .path("token").asText();
        JsonNode first = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "BAKE-77",
                "amount", new BigDecimal("100.00"),
                "customerToken", firstToken
        ), 200);
        assertThat(first.path("status").asText()).isEqualTo("SUCCESS");

        String secondToken = createTapToken(userToken, "500.00", terminalId)
                .path("token").asText();
        JsonNode duplicate = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "BAKE-77",
                "amount", new BigDecimal("100.00"),
                "customerToken", secondToken
        ), 200);

        assertThat(duplicate.path("status").asText()).isEqualTo("DUPLICATE");
        assertThat(duplicate.path("reason").asText()).isEqualTo("DUPLICATE_REFERENCE");
        assertThat(duplicate.path("duplicate").asBoolean()).isTrue();
        assertThat(duplicate.path("transactionReference").asText())
                .isEqualTo(first.path("transactionReference").asText());
        assertThat(duplicate.path("displayMessage").asText()).contains("ALREADY PAID");

        JsonNode differentAmount = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "BAKE-77",
                "amount", new BigDecimal("150.00"),
                "customerToken", secondToken
        ), 200);
        assertThat(differentAmount.path("status").asText()).isEqualTo("DUPLICATE");
        assertThat(differentAmount.path("message").asText()).contains("different amount");

        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("400.00"));
        // One seeded top-up plus exactly one successful payment.
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    @Test
    void tokenAmountLimitTerminalBindingAndExpiryAreEnforced() throws Exception {
        String userToken = register("Ravi Kumar", "9876543210").path("token").asText();
        topUp(userToken, "500.00", "seed-token-rules");
        JsonNode cafe = registerTerminal(userToken, "Cafe Counter");
        JsonNode gate = registerTerminal(userToken, "Metro Gate");
        String cafeId = cafe.path("terminalId").asText();
        String cafeKey = cafe.path("apiKey").asText();
        String gateId = gate.path("terminalId").asText();
        String gateKey = gate.path("apiKey").asText();

        String cappedToken = createTapToken(userToken, "100.00", cafeId)
                .path("token").asText();
        JsonNode overLimit = terminalPay(cafeId, cafeKey, Map.of(
                "terminalId", cafeId,
                "paymentReference", "OVER-LIMIT-1",
                "amount", new BigDecimal("150.00"),
                "customerToken", cappedToken
        ), 200);
        assertThat(overLimit.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(overLimit.path("reason").asText()).isEqualTo("TOKEN_AMOUNT_LIMIT");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("500.00"));

        JsonNode wrongTerminal = terminalPay(gateId, gateKey, Map.of(
                "terminalId", gateId,
                "paymentReference", "WRONG-TERMINAL-1",
                "amount", new BigDecimal("50.00"),
                "customerToken", cappedToken
        ), 200);
        assertThat(wrongTerminal.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(wrongTerminal.path("reason").asText()).isEqualTo("TOKEN_TERMINAL_MISMATCH");

        JsonNode mismatchedId = terminalPay(cafeId, cafeKey, Map.of(
                "terminalId", gateId,
                "paymentReference", "MISMATCH-1",
                "amount", new BigDecimal("50.00"),
                "customerToken", cappedToken
        ), 200);
        assertThat(mismatchedId.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(mismatchedId.path("reason").asText()).isEqualTo("TERMINAL_MISMATCH");

        // The capped token is still usable after rejected attempts.
        JsonNode withinLimit = terminalPay(cafeId, cafeKey, Map.of(
                "terminalId", cafeId,
                "paymentReference", "WITHIN-LIMIT-1",
                "amount", new BigDecimal("100.00"),
                "customerToken", cappedToken
        ), 200);
        assertThat(withinLimit.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("400.00"));

        String expiringToken = createTapToken(userToken, "100.00", cafeId)
                .path("token").asText();
        UUID authorizationId = UUID.fromString(expiringToken.substring(0, expiringToken.indexOf('.')));
        jdbcTemplate.update(
                "update payment_authorizations set expires_at = ? where id = ?",
                Timestamp.from(Instant.now().minusSeconds(5)),
                authorizationId
        );

        JsonNode expired = terminalPay(cafeId, cafeKey, Map.of(
                "terminalId", cafeId,
                "paymentReference", "EXPIRED-1",
                "amount", new BigDecimal("50.00"),
                "customerToken", expiringToken
        ), 200);
        assertThat(expired.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(expired.path("reason").asText()).isEqualTo("TOKEN_EXPIRED");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("400.00"));
    }

    @Test
    void blockedCardAndDailyLimitAreEnforced() throws Exception {
        String userToken = register("Ravi Kumar", "9876543210").path("token").asText();
        topUp(userToken, "1000.00", "seed-controls");
        JsonNode registration = registerTerminal(userToken, "Supermarket");
        String terminalId = registration.path("terminalId").asText();
        String apiKey = registration.path("apiKey").asText();

        putJson("/api/wallet/controls", Map.of("blocked", true), userToken, 200);
        String blockedToken = createTapToken(userToken, "1000.00", terminalId)
                .path("token").asText();
        JsonNode blocked = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "BLOCKED-1",
                "amount", new BigDecimal("50.00"),
                "customerToken", blockedToken
        ), 200);
        assertThat(blocked.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(blocked.path("reason").asText()).isEqualTo("CARD_BLOCKED");
        assertThat(blocked.path("displayMessage").asText()).contains("CARD BLOCKED");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("1000.00"));

        putJson("/api/wallet/controls", Map.of("blocked", false, "dailyLimit", new BigDecimal("100.00")), userToken, 200);

        String limitToken = createTapToken(userToken, "1000.00", terminalId)
                .path("token").asText();
        JsonNode aboveLimit = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "LIMIT-1",
                "amount", new BigDecimal("150.00"),
                "customerToken", limitToken
        ), 200);
        assertThat(aboveLimit.path("status").asText()).isEqualTo("FAILED");
        assertThat(aboveLimit.path("reason").asText()).isEqualTo("DAILY_LIMIT_EXCEEDED");
        assertThat(aboveLimit.path("displayMessage").asText()).contains("DAILY LIMIT");

        JsonNode atLimit = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "LIMIT-2",
                "amount", new BigDecimal("100.00"),
                "customerToken", limitToken
        ), 200);
        assertThat(atLimit.path("status").asText()).isEqualTo("SUCCESS");

        JsonNode controls = getJson("/api/wallet/controls", userToken, 200);
        assertThat(controls.path("spentToday").decimalValue())
                .isEqualByComparingTo(new BigDecimal("100.00"));
        assertThat(controls.path("remainingToday").decimalValue())
                .isEqualByComparingTo(new BigDecimal("0.00"));

        String afterLimitToken = createTapToken(userToken, "1000.00", terminalId)
                .path("token").asText();
        JsonNode afterLimit = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "LIMIT-3",
                "amount", new BigDecimal("1.00"),
                "customerToken", afterLimitToken
        ), 200);
        assertThat(afterLimit.path("status").asText()).isEqualTo("FAILED");
        assertThat(afterLimit.path("reason").asText()).isEqualTo("DAILY_LIMIT_EXCEEDED");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("900.00"));
    }

    @Test
    void invalidInactiveUnknownAndJwtOnlyTerminalAuthenticationIsRejected() throws Exception {
        String userToken = register("Ravi Kumar", "9876543210").path("token").asText();
        JsonNode registration = registerTerminal(userToken, "Cafe Counter");
        String terminalId = registration.path("terminalId").asText();
        String apiKey = registration.path("apiKey").asText();

        JsonNode noHeaders = terminalPay(null, null, Map.of(
                "terminalId", terminalId,
                "paymentReference", "AUTH-1",
                "amount", new BigDecimal("10.00"),
                "customerToken", "whatever"
        ), 401);
        assertThat(noHeaders.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(noHeaders.path("reason").asText()).isEqualTo("TERMINAL_CREDENTIALS_REQUIRED");

        JsonNode wrongKey = terminalPay(terminalId, "wrong-key", Map.of(
                "terminalId", terminalId,
                "paymentReference", "AUTH-2",
                "amount", new BigDecimal("10.00"),
                "customerToken", "whatever"
        ), 401);
        assertThat(wrongKey.path("reason").asText()).isEqualTo("INVALID_TERMINAL_CREDENTIALS");

        JsonNode unknownTerminal = terminalPay("TML-DOESNOTEXIST", apiKey, Map.of(
                "terminalId", "TML-DOESNOTEXIST",
                "paymentReference", "AUTH-3",
                "amount", new BigDecimal("10.00"),
                "customerToken", "whatever"
        ), 401);
        assertThat(unknownTerminal.path("reason").asText()).isEqualTo("INVALID_TERMINAL_CREDENTIALS");

        JsonNode userJwtOnly = postJson("/api/terminal/payments", Map.of(
                "terminalId", terminalId,
                "paymentReference", "AUTH-4",
                "amount", new BigDecimal("10.00"),
                "customerToken", "whatever"
        ), userToken, 401);
        assertThat(userJwtOnly.path("status").asText()).isEqualTo("UNAUTHORIZED");

        patchJson("/api/terminals/" + terminalId + "/status", Map.of("status", "INACTIVE"), userToken, 200);

        JsonNode inactive = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "AUTH-5",
                "amount", new BigDecimal("10.00"),
                "customerToken", "whatever"
        ), 401);
        assertThat(inactive.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(inactive.path("reason").asText()).isEqualTo("INACTIVE_TERMINAL");
    }

    @Test
    void terminalManagementIsOwnerOnlyAndNeverRevealsTheKeyAgain() throws Exception {
        String ownerToken = register("Ravi Kumar", "9876543210").path("token").asText();
        String otherToken = register("Sita Sharma", "9876543211").path("token").asText();

        JsonNode registration = registerTerminal(ownerToken, "Cafe Counter");
        String terminalId = registration.path("terminalId").asText();
        String originalKey = registration.path("apiKey").asText();

        JsonNode list = getJson("/api/terminals", ownerToken, 200);
        assertThat(list.isArray()).isTrue();
        assertThat(list).hasSize(1);
        assertThat(list.get(0).path("apiKey").isMissingNode()).isTrue();
        assertThat(list.get(0).path("terminalId").asText()).isEqualTo(terminalId);

        JsonNode details = getJson("/api/terminals/" + terminalId, ownerToken, 200);
        assertThat(details.path("apiKey").isMissingNode()).isTrue();
        assertThat(details.path("name").asText()).isEqualTo("Cafe Counter");
        assertThat(details.path("location").asText()).isEqualTo("MG Road");

        getJson("/api/terminals/" + terminalId, otherToken, 404);
        patchJson("/api/terminals/" + terminalId + "/status", Map.of("status", "INACTIVE"), otherToken, 404);
        postJson("/api/terminals/" + terminalId + "/rotate-key", Map.of(), otherToken, 404);

        JsonNode rotated = postJson(
                "/api/terminals/" + terminalId + "/rotate-key",
                Map.of(),
                ownerToken,
                200
        );
        String newKey = rotated.path("apiKey").asText();
        assertThat(newKey).isNotBlank().isNotEqualTo(originalKey);
        assertThat(rotated.path("message").asText()).contains("previous apiKey");

        postJson("/api/terminals", Map.of(), ownerToken, 400);
    }

    @Test
    void rotatingTheKeyInvalidatesTheOldKeyImmediately() throws Exception {
        String userToken = register("Ravi Kumar", "9876543210").path("token").asText();
        topUp(userToken, "500.00", "seed-rotation");
        JsonNode registration = registerTerminal(userToken, "Cafe Counter");
        String terminalId = registration.path("terminalId").asText();
        String oldKey = registration.path("apiKey").asText();

        String oldKeyToken = createTapToken(userToken, "100.00", terminalId)
                .path("token").asText();
        JsonNode rejected = terminalPay(terminalId, oldKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "ROTATE-OLD-1",
                "amount", new BigDecimal("50.00"),
                "customerToken", oldKeyToken
        ), 200);
        assertThat(rejected.path("status").asText()).isEqualTo("SUCCESS");

        JsonNode rotated = postJson(
                "/api/terminals/" + terminalId + "/rotate-key",
                Map.of(),
                userToken,
                200
        );
        String newKey = rotated.path("apiKey").asText();

        JsonNode withOldKey = terminalPay(terminalId, oldKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "ROTATE-OLD-2",
                "amount", new BigDecimal("50.00"),
                "customerToken", "irrelevant"
        ), 401);
        assertThat(withOldKey.path("reason").asText()).isEqualTo("INVALID_TERMINAL_CREDENTIALS");

        String newKeyToken = createTapToken(userToken, "100.00", terminalId)
                .path("token").asText();
        JsonNode withNewKey = terminalPay(terminalId, newKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "ROTATE-NEW-1",
                "amount", new BigDecimal("50.00"),
                "customerToken", newKeyToken
        ), 200);
        assertThat(withNewKey.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(walletBalance(userToken)).isEqualByComparingTo(new BigDecimal("400.00"));
    }

    @Test
    void phoneLinkedNfcCardPaysFromWalletAndCannotBeClaimedTwice() throws Exception {
        String ownerToken = register("Ravi Kumar", "9876543210").path("token").asText();
        String otherToken = register("Sita Sharma", "9876543211").path("token").asText();
        topUp(ownerToken, "500.00", "seed-phone-link");

        // Linking only binds the UID; it never changes the wallet balance.
        JsonNode linked = postJson("/api/cards/link", Map.of(
                "uid", "6caeb4e3",
                "label", "  White Card  "
        ), ownerToken, 200);
        String cardId = linked.path("id").asText();
        assertThat(cardId).isNotBlank();
        assertThat(linked.path("uid").asText()).isEqualTo("6CAEB4E3");
        assertThat(linked.path("label").asText()).isEqualTo("White Card");
        assertThat(linked.path("active").asBoolean()).isTrue();
        assertThat(linked.path("alreadyRegistered").asBoolean()).isFalse();
        assertThat(walletBalance(ownerToken)).isEqualByComparingTo(new BigDecimal("500.00"));

        // Re-linking your own card is idempotent and updates the label.
        JsonNode relinked = postJson("/api/cards/link", Map.of(
                "uid", "6CAEB4E3",
                "label", "Blue Tag"
        ), ownerToken, 200);
        assertThat(relinked.path("id").asText()).isEqualTo(cardId);
        assertThat(relinked.path("label").asText()).isEqualTo("Blue Tag");
        assertThat(relinked.path("alreadyRegistered").asBoolean()).isTrue();
        assertThat(getJson("/api/cards", ownerToken, 200)).hasSize(1);

        // Another account cannot claim the same tag.
        JsonNode conflict = postJson("/api/cards/link", Map.of(
                "uid", "6caeb4e3",
                "label", "Stolen Tag"
        ), otherToken, 409);
        assertThat(conflict.path("message").asText()).contains("already linked");
        assertThat(getJson("/api/cards", otherToken, 200)).isEmpty();

        // Invalid UIDs, missing auth and blank labels are rejected cleanly.
        postJson("/api/cards/link", Map.of("uid", "NOT-HEX"), ownerToken, 400);
        postJson("/api/cards/link", Map.of("uid", "6CAEB4E3"), null, 401);
        postJson("/api/cards/link", Map.of("uid", "C0F11C5C", "label", "x".repeat(81)),
                ownerToken, 400);

        // The phone-linked card pays at a terminal with UID only, debiting the
        // owner's shared wallet. No customer tap token is required.
        JsonNode registration = registerTerminal(ownerToken, "Cafe Counter");
        String terminalId = registration.path("terminalId").asText();
        String apiKey = registration.path("apiKey").asText();

        JsonNode payment = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "PHONE-LINK-PAY-1",
                "amount", new BigDecimal("75.00"),
                "nfcUid", "6caeb4e3"
        ), 200);
        assertThat(payment.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(payment.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("425.00"));
        // The hardware detects the same card name the customer set in the app.
        assertThat(payment.path("terminalName").asText()).isEqualTo("Blue Tag");
        assertThat(payment.path("displayMessage").asText()).contains("Blue Tag");
        JsonNode history = getJson("/api/wallet/transactions", ownerToken, 200);
        assertThat(findItem(history.path("items"), "PAY").path("sub").asText())
                .isEqualTo("Blue Tag");
        assertThat(walletBalance(ownerToken)).isEqualByComparingTo(new BigDecimal("425.00"));
        assertThat(getJson("/api/cards", ownerToken, 200).get(0).path("lastUsedAt").isNull())
                .isFalse();

        // Renaming the card in the phone app changes the name detected by the
        // terminal on the next tap.
        patchJson("/api/cards/" + cardId, Map.of("label", "Ravi Wallet Card"), ownerToken, 200);
        JsonNode renamedPayment = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "PHONE-LINK-PAY-RENAME",
                "amount", new BigDecimal("10.00"),
                "nfcUid", "6caeb4e3"
        ), 200);
        assertThat(renamedPayment.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(renamedPayment.path("terminalName").asText()).isEqualTo("Ravi Wallet Card");
        assertThat(findItem(getJson("/api/wallet/transactions", ownerToken, 200)
                .path("items"), "PAY").path("sub").asText()).isEqualTo("Ravi Wallet Card");
        assertThat(walletBalance(ownerToken)).isEqualByComparingTo(new BigDecimal("415.00"));

        // A phone-linked card can still be disabled by its owner; the terminal
        // then declines it without debiting the wallet.
        patchJson("/api/cards/" + cardId, Map.of("active", false), ownerToken, 200);
        JsonNode declined = terminalPay(terminalId, apiKey, Map.of(
                "terminalId", terminalId,
                "paymentReference", "PHONE-LINK-PAY-2",
                "amount", new BigDecimal("25.00"),
                "nfcUid", "6CAEB4E3"
        ), 200);
        assertThat(declined.path("status").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(declined.path("reason").asText()).isEqualTo("CARD_DISABLED");
        assertThat(walletBalance(ownerToken)).isEqualByComparingTo(new BigDecimal("415.00"));
    }

    private JsonNode register(String name, String phone) throws Exception {
        return postJson(
                "/api/auth/register",
                Map.of(
                        "name", name,
                        "phone", phone,
                        "age", 22,
                        "password", "Password@123"
                ),
                null,
                201
        );
    }

    private JsonNode topUp(String userToken, String amount, String clientRequestId) throws Exception {
        return postJson(
                "/api/wallet/add-money",
                Map.of(
                        "amount", new BigDecimal(amount),
                        "provider", "UPI",
                        "clientRequestId", clientRequestId
                ),
                userToken,
                200
        );
    }

    private JsonNode registerTerminal(String userToken, String name) throws Exception {
        return postJson(
                "/api/terminals",
                Map.of("name", name, "location", "MG Road"),
                userToken,
                201
        );
    }

    private JsonNode createTapToken(String userToken, String maxAmount, String terminalId)
            throws Exception {
        return postJson(
                "/api/payments/tap-tokens",
                Map.of(
                        "maxAmount", new BigDecimal(maxAmount),
                        "ttlSeconds", 120,
                        "terminalId", terminalId
                ),
                userToken,
                201
        );
    }

    private BigDecimal walletBalance(String userToken) throws Exception {
        return getJson("/api/wallet", userToken, 200).path("balance").decimalValue();
    }

    private JsonNode findItem(JsonNode items, String type) {
        for (JsonNode item : items) {
            if (type.equals(item.path("type").asText())) {
                return item;
            }
        }
        throw new AssertionError("No transaction of type " + type + " in " + items);
    }

    private JsonNode terminalPay(
            String terminalId,
            String apiKey,
            Map<String, Object> body,
            int expectedStatus
    ) throws Exception {
        return terminalPost("/api/terminal/payments", terminalId, apiKey, body, expectedStatus);
    }

    private JsonNode terminalPost(
            String path,
            String terminalId,
            String apiKey,
            Map<String, Object> body,
            int expectedStatus
    ) throws Exception {
        MockHttpServletRequestBuilder request = post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        if (terminalId != null) {
            request.header(TERMINAL_ID_HEADER, terminalId);
        }
        if (apiKey != null) {
            request.header(TERMINAL_KEY_HEADER, apiKey);
        }
        MvcResult result = mockMvc.perform(request)
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return readBody(result);
    }

    private JsonNode getJson(String path, String token, int expectedStatus) throws Exception {
        MvcResult result = mockMvc.perform(
                        get(path).header("Authorization", "Bearer " + token)
                )
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return readBody(result);
    }

    private JsonNode postJson(
            String path,
            Object body,
            String token,
            int expectedStatus
    ) throws Exception {
        MockHttpServletRequestBuilder request = post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        MvcResult result = mockMvc.perform(request)
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return readBody(result);
    }

    private JsonNode putJson(
            String path,
            Object body,
            String token,
            int expectedStatus
    ) throws Exception {
        MockHttpServletRequestBuilder request = put(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        MvcResult result = mockMvc.perform(request)
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return readBody(result);
    }

    private JsonNode patchJson(
            String path,
            Object body,
            String token,
            int expectedStatus
    ) throws Exception {
        MockHttpServletRequestBuilder request = patch(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        MvcResult result = mockMvc.perform(request)
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return readBody(result);
    }

    private JsonNode readBody(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        return body.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(body);
    }
}
