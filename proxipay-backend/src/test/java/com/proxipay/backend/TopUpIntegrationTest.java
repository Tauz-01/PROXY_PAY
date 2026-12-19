package com.proxipay.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.proxipay.backend.dto.AuthResponse;
import com.proxipay.backend.dto.RegisterRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public class TopUpIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    private String userToken;

    @BeforeEach
    void setUp() {
        String phone = "9" + UUID.randomUUID().toString().replaceAll("\\D", "").substring(0, 9);
        RegisterRequest registerRequest = new RegisterRequest("TopUp User", phone, 25, "Password@123");
        ResponseEntity<AuthResponse> authResponse = restTemplate.postForEntity("/api/auth/register", registerRequest, AuthResponse.class);
        assertThat(authResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(authResponse.getBody()).isNotNull();
        this.userToken = authResponse.getBody().token();
    }

    @Test
    void testTopUpCreateAndConfirmSuccess() {
        // 1. Create TopUp Intent (Status = PENDING)
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(userToken);

        Map<String, Object> createReq = Map.of(
                "amount", new BigDecimal("5.00"),
                "provider", "PHONEPE"
        );

        ResponseEntity<JsonNode> createResp = restTemplate.exchange(
                "/api/topup/create",
                HttpMethod.POST,
                new HttpEntity<>(createReq, headers),
                JsonNode.class
        );

        assertThat(createResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode createBody = createResp.getBody();
        assertThat(createBody).isNotNull();
        String txnId = createBody.path("txnId").asText();
        assertThat(txnId).startsWith("TOPUP-");
        assertThat(createBody.path("status").asText()).isEqualTo("PENDING");
        assertThat(createBody.path("upiUrl").asText()).contains("upi://pay");
        assertThat(createBody.path("upiUrl").asText()).contains("am=5.00");

        // 2. Confirm TopUp (Status = SUCCESS)
        Map<String, Object> confirmReq = Map.of(
                "txnId", txnId,
                "status", "SUCCESS"
        );

        ResponseEntity<JsonNode> confirmResp = restTemplate.exchange(
                "/api/topup/confirm",
                HttpMethod.POST,
                new HttpEntity<>(confirmReq, headers),
                JsonNode.class
        );

        assertThat(confirmResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode confirmBody = confirmResp.getBody();
        assertThat(confirmBody).isNotNull();
        assertThat(confirmBody.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(confirmBody.path("balance").asDouble()).isEqualTo(5.00);
        assertThat(confirmBody.path("duplicate").asBoolean()).isFalse();

        // 3. Re-confirm same TopUp (Idempotent - duplicate: true, balance unchanged)
        ResponseEntity<JsonNode> reconfirmResp = restTemplate.exchange(
                "/api/topup/confirm",
                HttpMethod.POST,
                new HttpEntity<>(confirmReq, headers),
                JsonNode.class
        );

        assertThat(reconfirmResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode reconfirmBody = reconfirmResp.getBody();
        assertThat(reconfirmBody).isNotNull();
        assertThat(reconfirmBody.path("duplicate").asBoolean()).isTrue();
        assertThat(reconfirmBody.path("balance").asDouble()).isEqualTo(5.00);
    }

    @Test
    void testTopUpCreateAndConfirmFailure() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(userToken);

        Map<String, Object> createReq = Map.of(
                "amount", new BigDecimal("10.00"),
                "provider", "GOOGLE_PAY"
        );

        ResponseEntity<JsonNode> createResp = restTemplate.exchange(
                "/api/topup/create",
                HttpMethod.POST,
                new HttpEntity<>(createReq, headers),
                JsonNode.class
        );

        String txnId = createResp.getBody().path("txnId").asText();

        // Confirm as FAILED
        Map<String, Object> confirmReq = Map.of(
                "txnId", txnId,
                "status", "FAILED"
        );

        ResponseEntity<JsonNode> confirmResp = restTemplate.exchange(
                "/api/topup/confirm",
                HttpMethod.POST,
                new HttpEntity<>(confirmReq, headers),
                JsonNode.class
        );

        assertThat(confirmResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(confirmResp.getBody().path("status").asText()).isEqualTo("FAILED");
        assertThat(confirmResp.getBody().path("balance").asDouble()).isEqualTo(0.00);
    }
}
