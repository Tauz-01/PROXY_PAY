package com.proxipay.backend;

import com.proxipay.backend.dto.AddMoneyRequest;
import com.proxipay.backend.dto.AuthResponse;
import com.proxipay.backend.dto.RegisterRequest;
import com.proxipay.backend.dto.TopUpResponse;
import com.proxipay.backend.entity.PaymentProvider;
import com.proxipay.backend.repository.NfcCardRepository;
import com.proxipay.backend.repository.PaymentAuthorizationRepository;
import com.proxipay.backend.repository.TerminalRepository;
import com.proxipay.backend.repository.UserRepository;
import com.proxipay.backend.repository.WalletRepository;
import com.proxipay.backend.repository.WalletTransactionRepository;
import com.proxipay.backend.service.AuthService;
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

@SpringBootTest
@ActiveProfiles("test")
class WalletConcurrencyIntegrationTest {

    @Autowired
    private AuthService authService;

    @Autowired
    private WalletService walletService;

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
    void concurrentDistinctTopUpsNeverLoseAnUpdate() throws Exception {
        UUID userId = createUser();
        int numberOfTopUps = 8;
        BigDecimal amount = new BigDecimal("100.00");

        List<TopUpResponse> responses = runConcurrently(numberOfTopUps, index ->
                walletService.addMoney(
                        userId,
                        new AddMoneyRequest(amount, PaymentProvider.UPI, "parallel-" + index)
                )
        );

        assertThat(responses).hasSize(numberOfTopUps);
        assertThat(responses).allMatch(response -> !response.duplicate());

        BigDecimal expectedBalance = amount.multiply(BigDecimal.valueOf(numberOfTopUps));
        assertThat(walletService.getWallet(userId).balance())
                .isEqualByComparingTo(expectedBalance);
        assertThat(transactionRepository.count()).isEqualTo(numberOfTopUps);
    }

    @Test
    void concurrentRequestsWithTheSameIdempotencyKeyCreditOnlyOnce() throws Exception {
        UUID userId = createUser();
        int attempts = 6;

        List<TopUpResponse> responses = runConcurrently(attempts, index ->
                walletService.addMoney(
                        userId,
                        new AddMoneyRequest(
                                new BigDecimal("250.00"),
                                PaymentProvider.GOOGLE_PAY,
                                "same-concurrent-key"
                        )
                )
        );

        assertThat(responses).hasSize(attempts);
        assertThat(responses.stream().filter(response -> !response.duplicate())).hasSize(1);
        assertThat(responses.stream().filter(TopUpResponse::duplicate)).hasSize(attempts - 1);

        assertThat(walletService.getWallet(userId).balance())
                .isEqualByComparingTo(new BigDecimal("250.00"));
        assertThat(transactionRepository.count()).isEqualTo(1);
    }

    private UUID createUser() {
        AuthResponse registration = authService.register(
                new RegisterRequest("Ravi Kumar", "9876543210", 22, "Password@123")
        );
        return registration.user().id();
    }

    private List<TopUpResponse> runConcurrently(
            int taskCount,
            ThrowingIntFunction<TopUpResponse> task
    ) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(taskCount);
        CountDownLatch ready = new CountDownLatch(taskCount);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<TopUpResponse>> futures = new ArrayList<>();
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

            List<TopUpResponse> responses = new ArrayList<>();
            for (Future<TopUpResponse> future : futures) {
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
