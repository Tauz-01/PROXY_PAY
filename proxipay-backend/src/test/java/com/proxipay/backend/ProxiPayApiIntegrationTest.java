package com.proxipay.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ProxiPayApiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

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
    void registrationCreatesUserAndZeroBalanceWallet() throws Exception {
        JsonNode response = register("Ravi Kumar", "9876543210", 22);

        assertThat(response.path("token").asText()).isNotBlank();
        assertThat(response.path("tokenType").asText()).isEqualTo("Bearer");
        assertThat(response.path("expiresIn").asLong()).isPositive();
        assertThat(response.path("user").path("name").asText()).isEqualTo("Ravi Kumar");
        assertThat(response.path("user").path("phone").asText()).isEqualTo("9876543210");
        assertThat(response.path("user").path("age").asInt()).isEqualTo(22);
        assertThat(response.path("user").path("cardNumber").asText()).isEqualTo("5332 9876 5432 3210");
        assertThat(response.path("wallet").path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("0.00"));
        assertThat(response.path("wallet").path("currency").asText()).isEqualTo("INR");
        assertThat(response.path("wallet").path("blocked").asBoolean()).isFalse();
        assertThat(response.path("wallet").path("dailyLimit").decimalValue())
                .isEqualByComparingTo(new BigDecimal("500.00"));

        String token = response.path("token").asText();
        JsonNode wallet = getJson("/api/wallet", token, 200);
        assertThat(wallet.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("0.00"));

        assertThat(userRepository.count()).isEqualTo(1);
        assertThat(walletRepository.count()).isEqualTo(1);
    }

    @Test
    void duplicateRegistrationIsRejected() throws Exception {
        register("Ravi Kumar", "9876543210", 22);

        JsonNode response = postJson(
                "/api/auth/register",
                Map.of(
                        "name", "Another User",
                        "phone", "9876543210",
                        "age", 30,
                        "password", "Password@123"
                ),
                null,
                409
        );
        assertThat(response.path("message").asText()).contains("already exists");
    }

    @Test
    void loginSucceedsWithCorrectPasswordAndFailsWithWrongPassword() throws Exception {
        register("Ravi Kumar", "9876543210", 22);

        JsonNode login = postJson(
                "/api/auth/login",
                Map.of("phone", "9876543210", "password", "Password@123"),
                null,
                200
        );
        assertThat(login.path("token").asText()).isNotBlank();
        assertThat(login.path("wallet").path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("0.00"));

        JsonNode badLogin = postJson(
                "/api/auth/login",
                Map.of("phone", "9876543210", "password", "WrongPassword1"),
                null,
                401
        );
        assertThat(badLogin.path("message").asText()).isEqualTo("Invalid phone or password");
    }

    @Test
    void profileRequiresJwtAndCanBeUpdated() throws Exception {
        JsonNode registration = register("Ravi Kumar", "9876543210", 22);
        String token = registration.path("token").asText();

        mockMvc.perform(get("/api/profile"))
                .andExpect(status().isUnauthorized());

        JsonNode profile = getJson("/api/profile", token, 200);
        assertThat(profile.path("name").asText()).isEqualTo("Ravi Kumar");
        assertThat(profile.path("age").asInt()).isEqualTo(22);

        JsonNode updated = putJson(
                "/api/profile",
                Map.of("name", "Ravi K", "age", 23),
                token,
                200
        );
        assertThat(updated.path("name").asText()).isEqualTo("Ravi K");
        assertThat(updated.path("age").asInt()).isEqualTo(23);
    }

    @Test
    void allFiveProvidersCreditTheWalletAndAppearInHistory() throws Exception {
        JsonNode registration = register("Ravi Kumar", "9876543210", 22);
        String token = registration.path("token").asText();

        List<ProviderCase> providers = List.of(
                new ProviderCase("UPI", "UPI"),
                new ProviderCase("PHONEPE", "PhonePe"),
                new ProviderCase("GOOGLE_PAY", "Google Pay"),
                new ProviderCase("BHIM_UPI", "BHIM UPI"),
                new ProviderCase("PAYTM", "Paytm")
        );

        int index = 0;
        for (ProviderCase provider : providers) {
            JsonNode topUp = postJson(
                    "/api/wallet/add-money",
                    Map.of(
                            "amount", new BigDecimal("100.00"),
                            "provider", provider.apiName(),
                            "clientRequestId", "topup-" + index
                    ),
                    token,
                    200
            );

            assertThat(topUp.path("duplicate").asBoolean()).isFalse();
            assertThat(topUp.path("provider").asText()).isEqualTo(provider.apiName());
            assertThat(topUp.path("providerDisplayName").asText()).isEqualTo(provider.displayName());
            assertThat(topUp.path("transaction").path("sub").asText())
                    .isEqualTo("via " + provider.displayName());
            assertThat(topUp.path("transaction").path("type").asText()).isEqualTo("ADD");
            assertThat(topUp.path("transaction").path("title").asText()).isEqualTo("Money Added");
            assertThat(topUp.path("balance").decimalValue())
                    .isEqualByComparingTo(new BigDecimal("100.00").multiply(BigDecimal.valueOf(index + 1)));
            index++;
        }

        JsonNode wallet = getJson("/api/wallet", token, 200);
        assertThat(wallet.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("500.00"));

        JsonNode history = getJson("/api/wallet/transactions", token, 200);
        assertThat(history.path("totalItems").asLong()).isEqualTo(5);
        assertThat(history.path("items")).hasSize(5);
        for (JsonNode item : history.path("items")) {
            assertThat(item.path("type").asText()).isEqualTo("ADD");
            assertThat(item.path("title").asText()).isEqualTo("Money Added");
            assertThat(item.path("amount").decimalValue())
                    .isEqualByComparingTo(new BigDecimal("100.00"));
            assertThat(item.path("time").asLong()).isPositive();
            assertThat(item.path("sub").asText()).startsWith("via ");
        }
    }

    @Test
    void addMoneyAcceptsAndroidDisplayLabels() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();

        JsonNode topUp = postJson(
                "/api/wallet/add-money",
                Map.of(
                        "amount", 150,
                        "method", "Pay with UPI",
                        "requestId", "android-style-request"
                ),
                token,
                200
        );

        assertThat(topUp.path("provider").asText()).isEqualTo("UPI");
        assertThat(topUp.path("transaction").path("sub").asText()).isEqualTo("via UPI");
        assertThat(topUp.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("150.00"));
    }

    @Test
    void duplicateClientRequestIdDoesNotDoubleCredit() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();
        Map<String, Object> request = Map.of(
                "amount", new BigDecimal("100.00"),
                "provider", "PHONEPE",
                "clientRequestId", "same-key-123"
        );

        JsonNode first = postJson("/api/wallet/add-money", request, token, 200);
        JsonNode second = postJson("/api/wallet/add-money", request, token, 200);

        assertThat(first.path("duplicate").asBoolean()).isFalse();
        assertThat(second.path("duplicate").asBoolean()).isTrue();
        assertThat(second.path("referenceId").asText())
                .isEqualTo(first.path("referenceId").asText());
        assertThat(second.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("100.00"));

        JsonNode wallet = getJson("/api/wallet", token, 200);
        assertThat(wallet.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("100.00"));

        JsonNode history = getJson("/api/wallet/transactions", token, 200);
        assertThat(history.path("totalItems").asLong()).isEqualTo(1);
    }

    @Test
    void reusingClientRequestIdWithDifferentDetailsIsRejected() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();

        postJson(
                "/api/wallet/add-money",
                Map.of(
                        "amount", 100,
                        "provider", "UPI",
                        "clientRequestId", "same-key-456"
                ),
                token,
                200
        );

        JsonNode conflict = postJson(
                "/api/wallet/add-money",
                Map.of(
                        "amount", 200,
                        "provider", "UPI",
                        "clientRequestId", "same-key-456"
                ),
                token,
                409
        );
        assertThat(conflict.path("message").asText()).contains("different top-up details");

        JsonNode wallet = getJson("/api/wallet", token, 200);
        assertThat(wallet.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("100.00"));
    }

    @Test
    void invalidTopUpsAreRejectedAndWalletIsUnchanged() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();

        postJson(
                "/api/wallet/add-money",
                Map.of("amount", 0, "provider", "UPI", "clientRequestId", "zero"),
                token,
                400
        );
        postJson(
                "/api/wallet/add-money",
                Map.of("amount", new BigDecimal("10000.01"), "provider", "UPI", "clientRequestId", "too-much"),
                token,
                400
        );
        postJson(
                "/api/wallet/add-money",
                Map.of("amount", "100.001", "provider", "UPI", "clientRequestId", "too-precise"),
                token,
                400
        );
        postJson(
                "/api/wallet/add-money",
                Map.of("amount", 100, "provider", "UPI"),
                token,
                400
        );

        String invalidProviderJson = """
                {"amount":100,"provider":"CASH","clientRequestId":"bad-provider"}
                """;
        postRaw("/api/wallet/add-money", invalidProviderJson, token, 400);

        JsonNode wallet = getJson("/api/wallet", token, 200);
        assertThat(wallet.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("0.00"));

        JsonNode history = getJson("/api/wallet/transactions", token, 200);
        assertThat(history.path("totalItems").asLong()).isZero();
    }

    @Test
    void cardControlsCanBlockAndChangeTheDailyLimit() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();

        JsonNode initial = getJson("/api/wallet/controls", token, 200);
        assertThat(initial.path("blocked").asBoolean()).isFalse();
        assertThat(initial.path("dailyLimit").decimalValue())
                .isEqualByComparingTo(new BigDecimal("500.00"));
        assertThat(initial.path("spentToday").decimalValue())
                .isEqualByComparingTo(new BigDecimal("0.00"));
        assertThat(initial.path("remainingToday").decimalValue())
                .isEqualByComparingTo(new BigDecimal("500.00"));

        JsonNode updated = putJson(
                "/api/wallet/controls",
                Map.of("blocked", true, "dailyLimit", new BigDecimal("1000.00")),
                token,
                200
        );
        assertThat(updated.path("blocked").asBoolean()).isTrue();
        assertThat(updated.path("dailyLimit").decimalValue())
                .isEqualByComparingTo(new BigDecimal("1000.00"));

        JsonNode wallet = getJson("/api/wallet", token, 200);
        assertThat(wallet.path("blocked").asBoolean()).isTrue();
        assertThat(wallet.path("dailyLimit").decimalValue())
                .isEqualByComparingTo(new BigDecimal("1000.00"));

        putJson(
                "/api/wallet/controls",
                Map.of("dailyLimit", new BigDecimal("123.00")),
                token,
                400
        );
        putJson("/api/wallet/controls", Map.of(), token, 400);
    }

    @Test
    void terminalNfcCannotBeUsedAsATopUpProvider() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();

        JsonNode response = postJson(
                "/api/wallet/add-money",
                Map.of(
                        "amount", 100,
                        "provider", "TERMINAL_NFC",
                        "clientRequestId", "bad-topup-provider"
                ),
                token,
                400
        );
        assertThat(response.path("message").asText()).contains("not a top-up provider");
    }

    @Test
    void invalidTokenAndMissingTokenAreRejected() throws Exception {
        mockMvc.perform(get("/api/wallet"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/wallet").header("Authorization", "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void walletsAndTransactionsAreIsolatedBetweenUsers() throws Exception {
        String firstToken = register("Ravi Kumar", "9876543210", 22).path("token").asText();
        String secondToken = register("Sita Devi", "9123456780", 25).path("token").asText();

        postJson(
                "/api/wallet/add-money",
                Map.of("amount", 500, "provider", "PAYTM", "clientRequestId", "first-user-topup"),
                firstToken,
                200
        );

        JsonNode secondWallet = getJson("/api/wallet", secondToken, 200);
        assertThat(secondWallet.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("0.00"));

        JsonNode secondHistory = getJson("/api/wallet/transactions", secondToken, 200);
        assertThat(secondHistory.path("totalItems").asLong()).isZero();

        JsonNode firstWallet = getJson("/api/wallet", firstToken, 200);
        assertThat(firstWallet.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("500.00"));
    }

    @Test
    void transactionsCanBeFilteredByType() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();
        postJson(
                "/api/wallet/add-money",
                Map.of("amount", 50, "provider", "UPI", "clientRequestId", "filter-1"),
                token,
                200
        );

        JsonNode addOnly = getJson("/api/wallet/transactions?type=ADD", token, 200);
        assertThat(addOnly.path("totalItems").asLong()).isEqualTo(1);

        JsonNode payOnly = getJson("/api/wallet/transactions?type=PAY", token, 200);
        assertThat(payOnly.path("totalItems").asLong()).isZero();

        getJson("/api/wallet/transactions?type=UNKNOWN", token, 400);
    }

    @Test
    void walletCreationEndpointIsIdempotent() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();

        JsonNode existing = postJson("/api/wallet", Map.of(), token, 200);
        assertThat(existing.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("0.00"));

        assertThat(walletRepository.count()).isEqualTo(1);
    }

    private JsonNode register(String name, String phone, int age) throws Exception {
        return postJson(
                "/api/auth/register",
                Map.of(
                        "name", name,
                        "phone", phone,
                        "age", age,
                        "password", "Password@123"
                ),
                null,
                201
        );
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
        var request = post(path)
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
        var request = put(path)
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

    private JsonNode postRaw(
            String path,
            String json,
            String token,
            int expectedStatus
    ) throws Exception {
        var request = post(path).contentType(MediaType.APPLICATION_JSON).content(json);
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

    private record ProviderCase(String apiName, String displayName) {
    }
}
