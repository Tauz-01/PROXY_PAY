package com.proxipay.backend;

import com.proxipay.backend.dto.AddMoneyRequest;
import com.proxipay.backend.dto.AuthResponse;
import com.proxipay.backend.dto.CreateTapTokenRequest;
import com.proxipay.backend.dto.RegisterRequest;
import com.proxipay.backend.dto.TapTokenResponse;
import com.proxipay.backend.dto.TerminalCardRegisterRequest;
import com.proxipay.backend.dto.TerminalPaymentRequest;
import com.proxipay.backend.dto.TerminalPaymentResponse;
import com.proxipay.backend.dto.TerminalRegisterRequest;
import com.proxipay.backend.dto.TerminalRegistrationResponse;
import com.proxipay.backend.entity.PaymentProvider;
import com.proxipay.backend.entity.PaymentStatus;
import com.proxipay.backend.repository.NfcCardRepository;
import com.proxipay.backend.repository.PaymentAuthorizationRepository;
import com.proxipay.backend.repository.TerminalRepository;
import com.proxipay.backend.repository.UserRepository;
import com.proxipay.backend.repository.WalletRepository;
import com.proxipay.backend.repository.WalletTransactionRepository;
import com.proxipay.backend.security.TerminalPrincipal;
import com.proxipay.backend.service.AuthService;
import com.proxipay.backend.service.NfcCardService;
import com.proxipay.backend.service.TapTokenService;
import com.proxipay.backend.service.TerminalPaymentService;
import com.proxipay.backend.service.TerminalService;
import com.proxipay.backend.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves that terminal payments are atomic: one customer tap token can only be
 * charged once, and concurrent retries of the same payment reference produce a
 * single debit.
 */
@SpringBootTest
@ActiveProfiles("test")
class TerminalConcurrencyIntegrationTest {

    @Autowired
    private AuthService authService;

    @Autowired
    private WalletService walletService;

    @Autowired
    private TerminalService terminalService;

    @Autowired
    private TapTokenService tapTokenService;

    @Autowired
    private NfcCardService nfcCardService;

    @Autowired
    private TerminalPaymentService terminalPaymentService;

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
    void concurrentTapsWithTheSameCustomerTokenChargeOnlyOnce() throws Exception {
        UUID userId = createFundedUser();
        TerminalPrincipal principal = createTerminal(userId, "Cafe Counter");
        String tapToken = createTapToken(userId, "300.00", principal.terminalId());

        List<TerminalPaymentResponse> responses = runConcurrently(4, index ->
                terminalPaymentService.process(principal, new TerminalPaymentRequest(
                        principal.terminalId(),
                        "CONCURRENT-TOKEN-" + index,
                        new BigDecimal("100.00"),
                        tapToken,
                        "04A1B2C3D4E5"
                ))
        );

        assertThat(responses).hasSize(4);
        List<TerminalPaymentResponse> successes = responses.stream()
                .filter(response -> response.status() == PaymentStatus.SUCCESS)
                .toList();
        List<TerminalPaymentResponse> rejected = responses.stream()
                .filter(response -> response.status() == PaymentStatus.UNAUTHORIZED)
                .toList();

        assertThat(successes).hasSize(1);
        assertThat(rejected).hasSize(3);
        assertThat(rejected).allMatch(response -> "TOKEN_ALREADY_USED".equals(response.reason()));

        assertThat(walletService.getWallet(userId).balance())
                .isEqualByComparingTo(new BigDecimal("400.00"));
        // One seeded top-up plus exactly one successful payment.
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    @Test
    void concurrentRetriesOfTheSamePaymentReferenceDebitOnlyOnce() throws Exception {
        UUID userId = createFundedUser();
        TerminalPrincipal principal = createTerminal(userId, "Cafe Counter");
        String tapToken = createTapToken(userId, "300.00", principal.terminalId());

        List<TerminalPaymentResponse> responses = runConcurrently(4, index ->
                terminalPaymentService.process(principal, new TerminalPaymentRequest(
                        principal.terminalId(),
                        "CONCURRENT-DUPLICATE-1",
                        new BigDecimal("100.00"),
                        tapToken,
                        null
                ))
        );

        assertThat(responses).hasSize(4);
        assertThat(responses.stream().filter(response -> response.status() == PaymentStatus.SUCCESS))
                .hasSize(1);
        assertThat(responses.stream().filter(response -> response.status() == PaymentStatus.DUPLICATE))
                .hasSize(3);
        assertThat(responses.stream().filter(TerminalPaymentResponse::duplicate)).hasSize(3);

        assertThat(walletService.getWallet(userId).balance())
                .isEqualByComparingTo(new BigDecimal("400.00"));
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    @Test
    void concurrentRetriesOfTheSameCardPaymentReferenceDebitOnlyOnce() throws Exception {
        UUID userId = createFundedUser();
        TerminalPrincipal principal = createTerminal(userId, "Cafe Counter");
        String registrationToken = createTapToken(userId, "300.00", principal.terminalId());
        nfcCardService.register(
                principal,
                new TerminalCardRegisterRequest(registrationToken, "6CAEB4E3", "Blue card")
        );

        List<TerminalPaymentResponse> responses = runConcurrently(4, index ->
                terminalPaymentService.process(principal, new TerminalPaymentRequest(
                        principal.terminalId(),
                        "CONCURRENT-CARD-1",
                        new BigDecimal("100.00"),
                        null,
                        "6caeb4e3"
                ))
        );

        assertThat(responses).hasSize(4);
        assertThat(responses.stream().filter(response -> response.status() == PaymentStatus.SUCCESS))
                .hasSize(1);
        assertThat(responses.stream().filter(response -> response.status() == PaymentStatus.DUPLICATE))
                .hasSize(3);
        assertThat(responses.stream().filter(TerminalPaymentResponse::duplicate)).hasSize(3);

        assertThat(walletService.getWallet(userId).balance())
                .isEqualByComparingTo(new BigDecimal("400.00"));
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    private UUID createFundedUser() {
        AuthResponse registration = authService.register(
                new RegisterRequest("Ravi Kumar", "9876543210", 22, "Password@123")
        );
        UUID userId = registration.user().id();
        walletService.addMoney(
                userId,
                new AddMoneyRequest(
                        new BigDecimal("500.00"),
                        PaymentProvider.UPI,
                        "seed-" + UUID.randomUUID()
                )
        );
        return userId;
    }

    private TerminalPrincipal createTerminal(UUID userId, String name) {
        TerminalRegistrationResponse terminal = terminalService.register(
                userId,
                new TerminalRegisterRequest(name, "MG Road")
        );
        // Only terminalId and name are used by the payment service.
        return new TerminalPrincipal(UUID.randomUUID(), terminal.terminalId(), terminal.name());
    }

    private String createTapToken(UUID userId, String maxAmount, String terminalId) {
        TapTokenResponse token = tapTokenService.create(
                userId,
                new CreateTapTokenRequest(new BigDecimal(maxAmount), 120, terminalId)
        );
        return token.token();
    }

    private List<TerminalPaymentResponse> runConcurrently(
            int taskCount,
            ThrowingIntFunction<TerminalPaymentResponse> task
    ) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(taskCount);
        CountDownLatch ready = new CountDownLatch(taskCount);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<TerminalPaymentResponse>> futures = new ArrayList<>();
            for (int i = 0; i < taskCount; i++) {
                final int index = i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Concurrent test did not start in time");
                    }
                    return task.apply(index);
                }));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<TerminalPaymentResponse> responses = new ArrayList<>();
            for (Future<TerminalPaymentResponse> future : futures) {
                responses.add(future.get(30, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    @FunctionalInterface
    private interface ThrowingIntFunction<R> {
        R apply(int index) throws Exception;
    }
}
