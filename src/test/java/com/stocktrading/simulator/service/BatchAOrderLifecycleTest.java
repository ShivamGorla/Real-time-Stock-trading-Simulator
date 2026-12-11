package com.stocktrading.simulator.service;

import com.stocktrading.simulator.dto.OrderRequest;
import com.stocktrading.simulator.dto.OrderResponse;
import com.stocktrading.simulator.exception.DuplicateOrderException;
import com.stocktrading.simulator.exception.OrderRejectedException;
import com.stocktrading.simulator.model.*;
import com.stocktrading.simulator.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("demo")
@AutoConfigureMockMvc
class BatchAOrderLifecycleTest {

    @Autowired private OrderService orderService;
    @Autowired private OrderRepository orderRepository;
    @Autowired private TradeRepository tradeRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private StockRepository stockRepository;
    @Autowired private WalletRepository walletRepository;
    @Autowired private WalletTransactionRepository walletTransactionRepository;
    @Autowired private HoldingRepository holdingRepository;
    @Autowired private WalletService walletService;
    @Autowired private OrderExecutionService orderExecutionService;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private MockMvc mockMvc;

    private User user;
    private Stock stock;

    @BeforeEach
    void setup() {
        tradeRepository.deleteAll();
        orderRepository.deleteAll();
        holdingRepository.deleteAll();
        walletTransactionRepository.deleteAll();
        walletRepository.deleteAll();
        userRepository.deleteAll();

        user = userRepository.save(new User("Batch A User", "batcha", "batcha@example.com", "hashedpw"));
        walletService.createWalletWithInitialBalance(user);
        stock = stockRepository.findBySymbolIgnoreCase("INFY")
                .orElseGet(() -> new Stock("INFY", "Infosys Ltd", new BigDecimal("1500.00")));
        stock.updatePrice(new BigDecimal("1500.00"));
        stock = stockRepository.save(stock);
    }

    @Test
    void insufficientFundsBuy_MarksOrderRejectedAndLeavesWalletUnchanged() {
        String cid = UUID.randomUUID().toString();
        OrderRejectedException ex = assertThrows(OrderRejectedException.class, () ->
                orderService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 100000)));

        assertEquals(OrderStatus.REJECTED, ex.getStatus());
        Order persisted = orderRepository.findByUserAndClientOrderId(user, cid).orElseThrow();
        assertEquals(OrderStatus.REJECTED, persisted.getStatus());
        assertEquals(0, tradeRepository.count());
        assertEquals(new BigDecimal("100000.00"), walletRepository.findByUserId(user.getId()).orElseThrow().getBalance());
    }

    @Test
    void insufficientHoldingsSell_MarksOrderRejectedWithoutExposingUserId() {
        String cid = UUID.randomUUID().toString();
        OrderRejectedException ex = assertThrows(OrderRejectedException.class, () ->
                orderService.createSellOrder("batcha", new OrderRequest(cid, "INFY", 5)));

        assertEquals(OrderStatus.REJECTED, ex.getStatus());
        assertFalse(ex.getMessage().contains(String.valueOf(user.getId())));
        Order persisted = orderRepository.findByUserAndClientOrderId(user, cid).orElseThrow();
        assertEquals(OrderStatus.REJECTED, persisted.getStatus());
        assertEquals(0, tradeRepository.count());
    }

    @Test
    void transientLockContention_PreservesRecoverablePending_AndSameKeyRetryExecutesOnce() {
        OrderExecutionService flakyExec = mock(OrderExecutionService.class);
        when(flakyExec.isSettlementAvailable()).thenReturn(true);
        when(flakyExec.executeOrder(anyLong(), anyString()))
                .thenThrow(new CannotAcquireLockException("Simulated transient deadlock"));

        OrderService flakyService = new OrderService(orderRepository, userRepository, stockRepository, flakyExec, transactionManager);
        ReflectionTestUtils.setField(flakyService, "autoExecute", true);

        String cid = UUID.randomUUID().toString();
        assertThrows(CannotAcquireLockException.class, () ->
                flakyService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 2)));

        Order pending = orderRepository.findByUserAndClientOrderId(user, cid).orElseThrow();
        assertEquals(OrderStatus.PENDING, pending.getStatus());
        assertEquals(0, tradeRepository.count());

        // Same-key retry via real OrderService recovers PENDING -> EXECUTED
        OrderResponse recovered = orderService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 2));
        assertEquals(OrderStatus.EXECUTED, recovered.getStatus());
        assertEquals(pending.getId(), recovered.getId());
        assertEquals(1, tradeRepository.count());
        assertEquals(new BigDecimal("97000.00"), walletRepository.findByUserId(user.getId()).orElseThrow().getBalance());
    }

    @Test
    void replayAfterExecuted_ReturnsOriginalTerms_AndRejectsParameterMismatch() {
        String cid = UUID.randomUUID().toString();
        OrderResponse first = orderService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 2));
        assertEquals(OrderStatus.EXECUTED, first.getStatus());

        // Price moves after execution; replay must preserve original execution price
        stock.updatePrice(new BigDecimal("1800.00"));
        stockRepository.save(stock);

        OrderResponse replay = orderService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 2));
        assertEquals(first.getId(), replay.getId());
        assertEquals(new BigDecimal("1500.00"), replay.getExecutionPrice());
        assertEquals(1, tradeRepository.count());

        assertThrows(DuplicateOrderException.class, () ->
                orderService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 3)));
    }

    @Test
    void replayAfterRejected_ThrowsRejectedWithoutReExecuting() {
        String cid = UUID.randomUUID().toString();
        assertThrows(OrderRejectedException.class, () ->
                orderService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 100000)));

        // Even if wallet is topped up later, replaying the same rejected clientOrderId does not execute
        walletService.executeCredit(user.getId(), new BigDecimal("500000000.00"), TransactionCategory.TOP_UP, "TOPUP-TEST", "Test topup");
        assertThrows(OrderRejectedException.class, () ->
                orderService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 100000)));
        assertEquals(0, tradeRepository.count());
    }

    @Test
    void concurrentSameKeyRetries_SettleAtMostOnce() throws Exception {
        String cid = UUID.randomUUID().toString();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        List<Future<OrderResponse>> futures = List.of(
                pool.submit(() -> { ready.countDown(); go.await(); return orderService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 3)); }),
                pool.submit(() -> { ready.countDown(); go.await(); return orderService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 3)); })
        );
        ready.await();
        go.countDown();

        OrderResponse r1 = futures.get(0).get();
        OrderResponse r2 = futures.get(1).get();
        pool.shutdown();

        assertEquals(OrderStatus.EXECUTED, r1.getStatus());
        assertEquals(OrderStatus.EXECUTED, r2.getStatus());
        assertEquals(r1.getId(), r2.getId());
        assertEquals(1, tradeRepository.count());
        assertEquals(new BigDecimal("95500.00"), walletRepository.findByUserId(user.getId()).orElseThrow().getBalance());
    }

    @Test
    void defaultProfileAutoExecuteFalse_PreservesIntentionalPending() {
        OrderService manualService = new OrderService(orderRepository, userRepository, stockRepository, orderExecutionService, transactionManager);
        ReflectionTestUtils.setField(manualService, "autoExecute", false);

        String cid = UUID.randomUUID().toString();
        OrderResponse first = manualService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 2));
        OrderResponse replay = manualService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 2));

        assertEquals(OrderStatus.PENDING, first.getStatus());
        assertEquals(OrderStatus.PENDING, replay.getStatus());
        assertEquals(first.getId(), replay.getId());
        assertEquals(0, tradeRepository.count());
    }

    @Test
    @WithMockUser(username = "batcha")
    void strictQuantityValidation_RejectsFractionalStringsBooleansNullZeroNegativeAndOverflow() throws Exception {
        String[] invalidQuantities = {"1.5", "1.0", "1e2", "1.5e1", "\"10\"", "true", "false", "null", "0", "-1", "100001", "2147483648", "-2147483649"};
        for (String q : invalidQuantities) {
            String json = "{\"clientOrderId\":\"" + UUID.randomUUID() + "\",\"symbol\":\"INFY\",\"quantity\":" + q + "}";
            mockMvc.perform(post("/api/orders/buy").with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json))
                    .andExpect(status().isBadRequest());
        }
        // Missing quantity key
        String missingQtyJson = "{\"clientOrderId\":\"" + UUID.randomUUID() + "\",\"symbol\":\"INFY\"}";
        mockMvc.perform(post("/api/orders/buy").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(missingQtyJson))
                .andExpect(status().isBadRequest());

        assertEquals(0, orderRepository.count());
        assertEquals(0, tradeRepository.count());
        assertEquals(new BigDecimal("100000.00"), walletRepository.findByUserId(user.getId()).orElseThrow().getBalance());

        // Valid integer succeeds and configured max (100000) passes quantity validation (reaches 422 REJECTED)
        String validJson = "{\"clientOrderId\":\"" + UUID.randomUUID() + "\",\"symbol\":\"INFY\",\"quantity\":1}";
        mockMvc.perform(post("/api/orders/buy").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validJson))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("EXECUTED"));

        String rejectJson = "{\"clientOrderId\":\"" + UUID.randomUUID() + "\",\"symbol\":\"INFY\",\"quantity\":100000}";
        mockMvc.perform(post("/api/orders/buy").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rejectJson))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.orderId").isNumber());
    }

    @Test
    void rejectionRaceLoss_WhenAlreadyExecuted_ReturnsExecutedAndNeverOverwrites() {
        OrderExecutionService racingExec = mock(OrderExecutionService.class);
        when(racingExec.isSettlementAvailable()).thenReturn(true);
        when(racingExec.executeOrder(anyLong(), anyString())).thenAnswer(inv -> {
            orderExecutionService.executeOrder(inv.getArgument(0), inv.getArgument(1));
            throw new com.stocktrading.simulator.exception.InsufficientFundsException("Simulated race after settlement");
        });

        OrderService racingService = new OrderService(orderRepository, userRepository, stockRepository, racingExec, transactionManager);
        ReflectionTestUtils.setField(racingService, "autoExecute", true);

        String cid = UUID.randomUUID().toString();
        OrderResponse response = racingService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 1));

        assertEquals(OrderStatus.EXECUTED, response.getStatus());
        Order persisted = orderRepository.findByUserAndClientOrderId(user, cid).orElseThrow();
        assertEquals(OrderStatus.EXECUTED, persisted.getStatus());
        assertEquals(1, tradeRepository.count());
        assertEquals(new BigDecimal("98500.00"), walletRepository.findByUserId(user.getId()).orElseThrow().getBalance());
        assertEquals(1, holdingRepository.findByUserIdAndStockId(user.getId(), stock.getId()).orElseThrow().getQuantity());
        assertEquals(2, walletTransactionRepository.count());
    }

    @Test
    void rejectionRaceLoss_WhenAlreadyRejected_ThrowsOrderRejectedWithoutOverwrite() {
        OrderExecutionService racingExec = mock(OrderExecutionService.class);
        when(racingExec.isSettlementAvailable()).thenReturn(true);
        when(racingExec.executeOrder(anyLong(), anyString())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            new org.springframework.transaction.support.TransactionTemplate(transactionManager)
                    .executeWithoutResult(s -> orderRepository.updateStatusIfCurrent(id, OrderStatus.PENDING, OrderStatus.REJECTED));
            throw new com.stocktrading.simulator.exception.InsufficientFundsException("Insufficient funds");
        });

        OrderService racingService = new OrderService(orderRepository, userRepository, stockRepository, racingExec, transactionManager);
        ReflectionTestUtils.setField(racingService, "autoExecute", true);

        String cid = UUID.randomUUID().toString();
        OrderRejectedException ex = assertThrows(OrderRejectedException.class, () ->
                racingService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 100000)));
        assertEquals(OrderStatus.REJECTED, ex.getStatus());
        assertEquals(OrderStatus.REJECTED, orderRepository.findByUserAndClientOrderId(user, cid).orElseThrow().getStatus());
        assertEquals(0, tradeRepository.count());
    }

    @Test
    void orderExecutionWithoutActiveTransaction_FailsClosed() {
        OrderExecutionServiceImpl raw = new OrderExecutionServiceImpl(
                orderRepository, stockRepository, tradeRepository, Optional.empty(), Optional.empty());
        assertThrows(IllegalStateException.class, () -> raw.executeOrder(1L, "batcha"));
    }

    @Test
    void manualOrderCreatedUnderDefaultProfile_ReplayedUnderDemoProfile_RemainsPendingAndManual() {
        OrderService manualService = new OrderService(orderRepository, userRepository, stockRepository, orderExecutionService, transactionManager);
        ReflectionTestUtils.setField(manualService, "autoExecute", false);

        String cid = UUID.randomUUID().toString();
        OrderResponse created = manualService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 2));
        assertEquals(OrderStatus.PENDING, created.getStatus());
        Order persisted = orderRepository.findByUserAndClientOrderId(user, cid).orElseThrow();
        assertEquals(OrderExecutionIntent.MANUAL, persisted.getExecutionIntent());

        // Replay under autoExecute=true (demo): must NEVER auto-recover MANUAL order
        OrderResponse replayed = orderService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 2));
        assertEquals(OrderStatus.PENDING, replayed.getStatus());
        assertEquals(OrderExecutionIntent.MANUAL, orderRepository.findByUserAndClientOrderId(user, cid).orElseThrow().getExecutionIntent());
        assertEquals(0, tradeRepository.count());
    }

    @Test
    void autoRecoverableOrderReplayedWhileAutoExecuteDisabled_RemainsPendingAndImmutableIntent() {
        OrderExecutionService flakyExec = mock(OrderExecutionService.class);
        when(flakyExec.isSettlementAvailable()).thenReturn(true);
        when(flakyExec.executeOrder(anyLong(), anyString())).thenThrow(new CannotAcquireLockException("Transient lock"));

        OrderService flakyAuto = new OrderService(orderRepository, userRepository, stockRepository, flakyExec, transactionManager);
        ReflectionTestUtils.setField(flakyAuto, "autoExecute", true);

        String cid = UUID.randomUUID().toString();
        assertThrows(CannotAcquireLockException.class, () ->
                flakyAuto.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 2)));
        assertEquals(OrderExecutionIntent.AUTO_RECOVERABLE, orderRepository.findByUserAndClientOrderId(user, cid).orElseThrow().getExecutionIntent());

        // Replay while autoExecute=false: stays PENDING and preserves AUTO_RECOVERABLE intent
        OrderService disabledService = new OrderService(orderRepository, userRepository, stockRepository, orderExecutionService, transactionManager);
        ReflectionTestUtils.setField(disabledService, "autoExecute", false);
        OrderResponse whileDisabled = disabledService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 2));
        assertEquals(OrderStatus.PENDING, whileDisabled.getStatus());
        assertEquals(OrderExecutionIntent.AUTO_RECOVERABLE, orderRepository.findByUserAndClientOrderId(user, cid).orElseThrow().getExecutionIntent());

        // Price changes before recovery; recovery under autoExecute=true settles at execution-time market price consistently
        stock.updatePrice(new BigDecimal("1525.00"));
        stockRepository.save(stock);

        OrderResponse recovered = orderService.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 2));
        assertEquals(OrderStatus.EXECUTED, recovered.getStatus());
        assertEquals(new BigDecimal("1500.00"), recovered.getQuotedPrice());
        assertEquals(new BigDecimal("1525.00"), recovered.getExecutionPrice());
        assertEquals(OrderExecutionIntent.AUTO_RECOVERABLE, orderRepository.findByUserAndClientOrderId(user, cid).orElseThrow().getExecutionIntent());
        assertEquals(new BigDecimal("96950.00"), walletRepository.findByUserId(user.getId()).orElseThrow().getBalance());
        assertEquals(new BigDecimal("1525.00"), tradeRepository.findAll().get(0).getExecutionPrice());
    }

    @Test
    void autoExecuteWithUnavailableSettlement_RecordsAutoRecoverableNotManual() {
        OrderExecutionService unavailable = mock(OrderExecutionService.class);
        when(unavailable.isSettlementAvailable()).thenReturn(false);

        OrderService svc = new OrderService(orderRepository, userRepository, stockRepository, unavailable, transactionManager);
        ReflectionTestUtils.setField(svc, "autoExecute", true);

        String cid = UUID.randomUUID().toString();
        OrderResponse created = svc.createBuyOrder("batcha", new OrderRequest(cid, "INFY", 1));
        assertEquals(OrderStatus.PENDING, created.getStatus());
        assertEquals(OrderExecutionIntent.AUTO_RECOVERABLE, orderRepository.findByUserAndClientOrderId(user, cid).orElseThrow().getExecutionIntent());
    }

    @Test
    void legacyUnknownPendingOrder_FailsClosedAndExecutedOrRejectedLegacyReplayWorks() {
        // Historical LEGACY_UNKNOWN PENDING order
        String pendingCid = UUID.randomUUID().toString();
        Order legacyPending = orderRepository.save(new Order(
                pendingCid, user, stock, OrderSide.BUY, 2,
                new BigDecimal("1500.00"), new BigDecimal("3000.00"), Instant.now().minusSeconds(3600)
        ));
        assertEquals(OrderExecutionIntent.LEGACY_UNKNOWN, legacyPending.getExecutionIntent());

        assertThrows(IllegalStateException.class, () ->
                orderService.createBuyOrder("batcha", new OrderRequest(pendingCid, "INFY", 2)));
        assertEquals(OrderStatus.PENDING, orderRepository.findById(legacyPending.getId()).orElseThrow().getStatus());
        assertEquals(0, tradeRepository.count());

        // Historical LEGACY_UNKNOWN EXECUTED order replays idempotently
        String execCid = UUID.randomUUID().toString();
        Order legacyExec = new Order(execCid, user, stock, OrderSide.BUY, 1,
                new BigDecimal("1500.00"), new BigDecimal("1500.00"), Instant.now().minusSeconds(7200));
        legacyExec.transitionTo(OrderStatus.EXECUTED, new BigDecimal("1500.00"), Instant.now().minusSeconds(7199));
        orderRepository.save(legacyExec);
        OrderResponse execReplay = orderService.createBuyOrder("batcha", new OrderRequest(execCid, "INFY", 1));
        assertEquals(OrderStatus.EXECUTED, execReplay.getStatus());

        // Historical LEGACY_UNKNOWN REJECTED order replays as REJECTED without execution
        String rejCid = UUID.randomUUID().toString();
        Order legacyRej = new Order(rejCid, user, stock, OrderSide.BUY, 1,
                new BigDecimal("1500.00"), new BigDecimal("1500.00"), Instant.now().minusSeconds(7200));
        legacyRej.transitionTo(OrderStatus.REJECTED, null, null);
        orderRepository.save(legacyRej);
        assertThrows(OrderRejectedException.class, () ->
                orderService.createBuyOrder("batcha", new OrderRequest(rejCid, "INFY", 1)));
    }

    @Test
    void crossUserSameClientOrderId_IsIsolatedAndHistoricalPendingUntouched() {
        User other = userRepository.save(new User("Other User", "otheru", "otheru@example.com", "hashedpw"));
        walletService.createWalletWithInitialBalance(other);

        // Historical pending order for batcha
        Order historical = orderRepository.save(new Order(
                UUID.randomUUID().toString(), user, stock, OrderSide.BUY, 1,
                new BigDecimal("1500.00"), new BigDecimal("1500.00"), Instant.now().minusSeconds(3600)
        ));

        String sharedCid = UUID.randomUUID().toString();
        OrderResponse rA = orderService.createBuyOrder("batcha", new OrderRequest(sharedCid, "INFY", 1));
        OrderResponse rB = orderService.createBuyOrder("otheru", new OrderRequest(sharedCid, "INFY", 2));

        assertNotEquals(rA.getId(), rB.getId());
        assertEquals(OrderStatus.EXECUTED, rA.getStatus());
        assertEquals(OrderStatus.EXECUTED, rB.getStatus());
        assertEquals(OrderStatus.PENDING, orderRepository.findById(historical.getId()).orElseThrow().getStatus());
    }
}
