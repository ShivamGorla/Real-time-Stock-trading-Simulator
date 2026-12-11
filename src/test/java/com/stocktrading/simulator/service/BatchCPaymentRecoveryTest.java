package com.stocktrading.simulator.service;

import com.stocktrading.simulator.dto.PaymentResponse;
import com.stocktrading.simulator.model.*;
import com.stocktrading.simulator.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles({"test", "demo"})
class BatchCPaymentRecoveryTest {

    @Autowired private PaymentService paymentService;
    @Autowired private WalletService walletService;
    @Autowired private UserRepository userRepository;
    @Autowired private WalletRepository walletRepository;
    @Autowired private WalletTransactionRepository walletTransactionRepository;
    @Autowired private PaymentTransactionRepository paymentTransactionRepository;

    private User newUser(String prefix) {
        String s = prefix + "_" + System.nanoTime();
        User u = userRepository.save(new User(prefix, s, s + "@example.com", "hashedPass123"));
        walletService.createWalletWithInitialBalance(u);
        return u;
    }

    private String key() {
        return "pay_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    @Test
    void paymentLifecycle_successExactCapOverCapRejectionSmallerRetryAndReplay() {
        User user = newUser("paylife");
        // Raise wallet to MAX_BALANCE - 500.00
        BigDecimal toNearCap = Wallet.MAX_BALANCE.subtract(WalletService.INITIAL_BALANCE).subtract(new BigDecimal("500.00"));
        walletService.executeCredit(user.getId(), toNearCap, TransactionCategory.TOP_UP, "SETUP-" + System.nanoTime(), "setup");
        Wallet wallet = walletRepository.findByUserId(user.getId()).orElseThrow();
        long txnsBefore = walletTransactionRepository.count();

        // 3 & 4 & 5: Exceed MAX_BALANCE by 0.01 (500.01) -> terminal FAILED, zero financial mutations
        String overKey = key();
        PaymentResponse overResp = paymentService.topUp(user.getUsername(), overKey, new BigDecimal("500.01"));
        assertEquals("FAILED", overResp.status());
        assertNotNull(overResp.failureReason());
        assertEquals(Wallet.MAX_BALANCE.subtract(new BigDecimal("500.00")), walletRepository.findById(wallet.getId()).orElseThrow().getBalance());
        assertEquals(txnsBefore, walletTransactionRepository.count());

        // 8: Replay of rejected payment returns FAILED without reviving or crediting
        PaymentResponse overReplay = paymentService.topUp(user.getUsername(), overKey, new BigDecimal("500.01"));
        assertEquals(overResp.id(), overReplay.id());
        assertEquals("FAILED", overReplay.status());
        assertEquals(txnsBefore, walletTransactionRepository.count());

        // 9: Same-key request with mismatched amount throws IllegalArgumentException
        assertThrows(IllegalArgumentException.class, () ->
                paymentService.topUp(user.getUsername(), overKey, new BigDecimal("200.00")));

        // 1 & 2 & 6: Smaller valid top-up reaching exact MAX_BALANCE (500.00) succeeds after rejection!
        String okKey = key();
        PaymentResponse okResp = paymentService.topUp(user.getUsername(), okKey, new BigDecimal("500.00"));
        assertEquals("SUCCESS", okResp.status());
        assertEquals(Wallet.MAX_BALANCE, walletRepository.findById(wallet.getId()).orElseThrow().getBalance());
        assertEquals(txnsBefore + 1, walletTransactionRepository.count());

        // 7 & 13: Replay of successful payment & lost-response lookup via get(username, id)
        PaymentResponse okReplay = paymentService.topUp(user.getUsername(), okKey, new BigDecimal("500.00"));
        assertEquals(okResp.id(), okReplay.id());
        assertEquals("SUCCESS", okReplay.status());
        assertEquals(txnsBefore + 1, walletTransactionRepository.count());
        assertEquals(okResp.id(), paymentService.get(user.getUsername(), okResp.id()).id());
    }

    @Test
    void paymentConcurrency_identicalAndDistinctKeysNearCapAndUserIsolation() throws Exception {
        User alice = newUser("payalice");
        User bob = newUser("paybob");
        BigDecimal toNearCap = Wallet.MAX_BALANCE.subtract(WalletService.INITIAL_BALANCE).subtract(new BigDecimal("300.00"));
        walletService.executeCredit(alice.getId(), toNearCap, TransactionCategory.TOP_UP, "SETUP-A-" + System.nanoTime(), "setup");

        // 10: Concurrent identical payment requests (200.00) -> credited once
        String sameKey = key();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Callable<PaymentResponse>> sameKeyTasks = List.of(
                () -> paymentService.topUp(alice.getUsername(), sameKey, new BigDecimal("200.00")),
                () -> paymentService.topUp(alice.getUsername(), sameKey, new BigDecimal("200.00")),
                () -> paymentService.topUp(alice.getUsername(), sameKey, new BigDecimal("200.00"))
        );
        List<Future<PaymentResponse>> sameResults = pool.invokeAll(sameKeyTasks);
        long successCount = 0;
        for (Future<PaymentResponse> f : sameResults) {
            try {
                if ("SUCCESS".equals(f.get().status())) successCount++;
            } catch (ExecutionException ignored) {}
        }
        assertTrue(successCount >= 1);
        assertEquals(Wallet.MAX_BALANCE.subtract(new BigDecimal("100.00")),
                walletRepository.findByUserId(alice.getId()).orElseThrow().getBalance());

        // 11: Concurrent different payments near remaining 100.00 cap (two 100.00 requests) -> at most one succeeds; cap never exceeded
        String k1 = key();
        String k2 = key();
        List<Future<PaymentResponse>> capResults = pool.invokeAll(List.of(
                () -> paymentService.topUp(alice.getUsername(), k1, new BigDecimal("100.00")),
                () -> paymentService.topUp(alice.getUsername(), k2, new BigDecimal("100.00"))
        ));
        pool.shutdown();
        for (Future<PaymentResponse> f : capResults) {
            try { f.get(); } catch (ExecutionException ignored) {}
        }
        // Retry both keys safely (any optimistic-lock transient failure resolves to SUCCESS or FAILED)
        PaymentResponse r1 = paymentService.topUp(alice.getUsername(), k1, new BigDecimal("100.00"));
        PaymentResponse r2 = paymentService.topUp(alice.getUsername(), k2, new BigDecimal("100.00"));
        assertEquals(1, List.of(r1.status(), r2.status()).stream().filter("SUCCESS"::equals).count());
        assertEquals(1, List.of(r1.status(), r2.status()).stream().filter("FAILED"::equals).count());
        assertEquals(Wallet.MAX_BALANCE, walletRepository.findByUserId(alice.getId()).orElseThrow().getBalance());

        // 14: Cross-user isolation: Bob cannot fetch Alice's payment, and Bob can reuse the same Idempotency-Key string
        assertThrows(ResponseStatusException.class, () -> paymentService.get(bob.getUsername(), r1.id()));
        PaymentResponse bobResp = paymentService.topUp(bob.getUsername(), sameKey, new BigDecimal("150.00"));
        assertEquals("SUCCESS", bobResp.status());
        assertEquals(WalletService.INITIAL_BALANCE.add(new BigDecimal("150.00")),
                walletRepository.findByUserId(bob.getId()).orElseThrow().getBalance());
    }

    @Test
    void paymentRejectionRaceLoss_whenConcurrentTransactionAlreadySucceeded_returnsSuccessAndNeverOverwrites() {
        User alice = newUser("payrace");
        PaymentTransaction existingSuccess = new PaymentTransaction(alice, key(), new BigDecimal("250.00"));
        // Simulate a concurrent transaction having already committed SUCCESS while our settle() catches cap exceeded
        PaymentTransactionRepository mockRepo = org.mockito.Mockito.mock(PaymentTransactionRepository.class);
        UserRepository mockUsers = org.mockito.Mockito.mock(UserRepository.class);
        com.stocktrading.simulator.port.WalletTopUpPort mockPort = org.mockito.Mockito.mock(com.stocktrading.simulator.port.WalletTopUpPort.class);
        org.springframework.transaction.PlatformTransactionManager mockTxManager =
                new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
                    @Override protected Object doGetTransaction() { return new Object(); }
                    @Override protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) {}
                    @Override protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) {}
                    @Override protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) {}
                };

        PaymentTransaction pending = new PaymentTransaction(alice, existingSuccess.getIdempotencyKey(), new BigDecimal("250.00"));
        org.springframework.test.util.ReflectionTestUtils.setField(pending, "id", 999L);
        org.springframework.test.util.ReflectionTestUtils.setField(existingSuccess, "id", 999L);
        org.springframework.test.util.ReflectionTestUtils.setField(existingSuccess, "status", PaymentTransaction.Status.SUCCESS);

        org.mockito.Mockito.when(mockUsers.findByUsername(alice.getUsername())).thenReturn(java.util.Optional.of(alice));
        org.mockito.Mockito.when(mockRepo.findByUserAndIdempotencyKey(alice, existingSuccess.getIdempotencyKey()))
                .thenReturn(java.util.Optional.of(pending));
        org.mockito.Mockito.when(mockRepo.findById(999L))
                .thenReturn(java.util.Optional.of(pending))
                .thenReturn(java.util.Optional.of(existingSuccess));
        org.mockito.Mockito.when(mockRepo.transition(999L, PaymentTransaction.Status.PENDING, PaymentTransaction.Status.SUCCESS, null, null))
                .thenReturn(1);
        org.mockito.Mockito.when(mockRepo.transition(
                        org.mockito.Mockito.eq(999L),
                        org.mockito.Mockito.eq(PaymentTransaction.Status.PENDING),
                        org.mockito.Mockito.eq(PaymentTransaction.Status.SUCCESS),
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.isNull()))
                .thenReturn(1);
        org.mockito.Mockito.doThrow(new com.stocktrading.simulator.exception.WalletBalanceLimitExceededException("cap"))
                .when(mockPort).creditTopUp(org.mockito.Mockito.any(), org.mockito.Mockito.any(), org.mockito.Mockito.any());
        // Conditional PENDING -> FAILED returns 0 because concurrent tx already transitioned to SUCCESS
        org.mockito.Mockito.when(mockRepo.transition(
                        org.mockito.Mockito.eq(999L),
                        org.mockito.Mockito.eq(PaymentTransaction.Status.PENDING),
                        org.mockito.Mockito.eq(PaymentTransaction.Status.FAILED),
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.any()))
                .thenReturn(0);

        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<com.stocktrading.simulator.port.WalletTopUpPort> provider =
                org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        org.mockito.Mockito.when(provider.getIfAvailable()).thenReturn(mockPort);

        PaymentService isolatedService = new PaymentService(
                mockUsers, mockRepo, provider, mockTxManager,
                new BigDecimal("100"), new BigDecimal("500000"), new BigDecimal("666.66")
        );

        PaymentResponse resp = isolatedService.topUp(alice.getUsername(), existingSuccess.getIdempotencyKey(), new BigDecimal("250.00"));
        assertEquals("SUCCESS", resp.status());
        org.mockito.Mockito.verify(mockRepo).transition(
                org.mockito.Mockito.eq(999L),
                org.mockito.Mockito.eq(PaymentTransaction.Status.PENDING),
                org.mockito.Mockito.eq(PaymentTransaction.Status.FAILED),
                org.mockito.Mockito.any(),
                org.mockito.Mockito.any()
        );
    }
}
