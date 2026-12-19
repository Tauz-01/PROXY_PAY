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
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GooptionPaymentIntegrationTest {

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
    void gooptionTagPaymentDebitsWalletAndAppearsInHistory() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();
        topUp(token, "500.00", "topup-1");

        JsonNode payment = pay(
                token,
                "Gooption Cafe",
                "120.50",
                "TAG-0001",
                "goop-0001",
                200
        );

        assertThat(payment.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(payment.path("duplicate").asBoolean()).isFalse();
        assertThat(payment.path("merchant").asText()).isEqualTo("Gooption Cafe");
        assertThat(payment.path("tagId").asText()).isEqualTo("TAG-0001");
        assertThat(payment.path("amount").decimalValue())
                .isEqualByComparingTo(new BigDecimal("120.50"));
        assertThat(payment.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("379.50"));
        assertThat(payment.path("referenceId").asText()).startsWith("TXN-");

        JsonNode transaction = payment.path("transaction");
        assertThat(transaction.path("type").asText()).isEqualTo("PAY");
        assertThat(transaction.path("title").asText()).isEqualTo("Payment to Merchant");
        assertThat(transaction.path("sub").asText()).isEqualTo("Gooption Cafe");
        assertThat(transaction.path("provider").asText()).isEqualTo("GOOPTION_TAG");
        assertThat(transaction.path("providerDisplayName").asText()).isEqualTo("Gooption Card");
        assertThat(transaction.path("balanceAfter").decimalValue())
                .isEqualByComparingTo(new BigDecimal("379.50"));

        JsonNode wallet = getJson("/api/wallet", token, 200);
        assertThat(wallet.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("379.50"));

        JsonNode history = getJson("/api/wallet/transactions", token, 200);
        assertThat(history.path("totalItems").asLong()).isEqualTo(2);
        JsonNode first = history.path("items").get(0);
        assertThat(first.path("type").asText()).isEqualTo("PAY");
        assertThat(first.path("sub").asText()).isEqualTo("Gooption Cafe");
    }

    @Test
    void replayingSameClientRequestIdDoesNotDebitTwice() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();
        topUp(token, "500.00", "topup-1");

        pay(token, "Gooption Cafe", "120.50", "TAG-0001", "goop-0001", 200);
        JsonNode replay = pay(token, "Gooption Cafe", "120.50", "TAG-0001", "goop-0001", 200);

        assertThat(replay.path("duplicate").asBoolean()).isTrue();
        assertThat(replay.path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("379.50"));
        assertThat(getJson("/api/wallet", token, 200).path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("379.50"));
        assertThat(getJson("/api/wallet/transactions", token, 200).path("totalItems").asLong())
                .isEqualTo(2);
    }

    @Test
    void sameClientRequestIdWithDifferentDetailsIsRejected() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();
        topUp(token, "500.00", "topup-1");
        pay(token, "Gooption Cafe", "120.50", "TAG-0001", "goop-0001", 200);

        JsonNode conflict = pay(token, "Gooption Cafe", "130.50", "TAG-0001", "goop-0001", 409);
        assertThat(conflict.path("message").asText()).contains("different payment details");
        assertThat(getJson("/api/wallet", token, 200).path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("379.50"));
    }

    @Test
    void insufficientBalanceIsRejectedWithoutDebit() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();
        topUp(token, "50.00", "topup-1");

        JsonNode response = pay(token, "Gooption Cafe", "60.00", "TAG-0001", "goop-0001", 409);
        assertThat(response.path("message").asText()).contains("Insufficient wallet balance");
        assertThat(getJson("/api/wallet", token, 200).path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("50.00"));
    }

    @Test
    void blockedCardAndDailyLimitAreEnforced() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();
        topUp(token, "1000.00", "topup-1");

        putJson("/api/wallet/controls", Map.of("blocked", true), token, 200);
        JsonNode blocked = pay(token, "Gooption Cafe", "10.00", "TAG-1", "goop-1", 409);
        assertThat(blocked.path("message").asText()).contains("blocked");

        putJson("/api/wallet/controls", Map.of("blocked", false, "dailyLimit", 100.00), token, 200);
        JsonNode overLimit = pay(token, "Gooption Cafe", "101.00", "TAG-2", "goop-2", 409);
        assertThat(overLimit.path("message").asText()).contains("Daily spending limit");
        assertThat(getJson("/api/wallet", token, 200).path("balance").decimalValue())
                .isEqualByComparingTo(new BigDecimal("1000.00"));
    }

    @Test
    void validationAndAuthenticationAreEnforced() throws Exception {
        String token = register("Ravi Kumar", "9876543210", 22).path("token").asText();

        pay(token, "", "10.00", "TAG-1", "goop-1", 400);
        pay(token, "Gooption Cafe", "0.50", "TAG-1", "goop-1", 400);
        pay(token, "Gooption Cafe", "10001.00", "TAG-1", "goop-1", 400);
        pay(token, "Gooption Cafe", "10.00", "TAG-1", null, 400);

        postJson(
                "/api/payments/gooption",
                paymentBody("Gooption Cafe", "10.00", "TAG-1", "goop-1"),
                null,
                401
        );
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

    private void topUp(String token, String amount, String clientRequestId) throws Exception {
        postJson(
                "/api/wallet/add-money",
                Map.of(
                        "amount", new BigDecimal(amount),
                        "provider", "UPI",
                        "clientRequestId", clientRequestId
                ),
                token,
                200
        );
    }

    private JsonNode pay(
            String token,
            String merchant,
            String amount,
            String tagId,
            String clientRequestId,
            int expectedStatus
    ) throws Exception {
        return postJson(
                "/api/payments/gooption",
                paymentBody(merchant, amount, tagId, clientRequestId),
                token,
                expectedStatus
        );
    }

    private Map<String, Object> paymentBody(
            String merchant,
            String amount,
            String tagId,
            String clientRequestId
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("merchant", merchant);
        body.put("amount", new BigDecimal(amount));
        body.put("tagId", tagId);
        if (clientRequestId != null) {
            body.put("clientRequestId", clientRequestId);
        }
        return body;
    }

    private JsonNode getJson(String path, String token, int expectedStatus) throws Exception {
        MvcResult result = mockMvc.perform(
                        get(path).header("Authorization", "Bearer " + token)
                )
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return readBody(result);
    }

    private JsonNode postJson(String path, Object body, String token, int expectedStatus)
            throws Exception {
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

    private JsonNode putJson(String path, Object body, String token, int expectedStatus)
            throws Exception {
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

    private JsonNode readBody(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        return body.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(body);
    }
}
