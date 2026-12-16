package com.stocktrading.simulator.service;

import com.stocktrading.simulator.assistant.service.TradeProposalService;
import com.stocktrading.simulator.dto.PaymentResponse;
import com.stocktrading.simulator.model.*;
import com.stocktrading.simulator.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Baseline reproduction of FIN-006 and FIN-007 prior to Batch C fixes.
 */
@SpringBootTest
@ActiveProfiles({"test", "demo"})
@TestPropertySource(properties = {"stock.order.max-quantity=500"})
class BatchCDefectReproductionTest {

    @Autowired private PaymentService paymentService;
    @Autowired private WalletService walletService;
    @Autowired private TradeProposalService tradeProposalService;
    @Autowired private UserRepository userRepository;
    @Autowired private WalletRepository walletRepository;
    @Autowired private PaymentTransactionRepository paymentTransactionRepository;
    @Autowired private StockRepository stockRepository;
    @Autowired private HoldingRepository holdingRepository;

    @Test
    void fin006_walletCapTopUpConflict_leavesPendingIntentAndBlocksSmallerValidTopUp() {
        String suffix = "fin006_" + System.nanoTime();
        User user = userRepository.save(new User("Fin006 User", suffix, suffix + "@example.com", "hashedPass123"));
        walletService.createWalletWithInitialBalance(user);
        // Raise wallet balance to MAX_BALANCE - 200.00
        BigDecimal nearCapDelta = Wallet.MAX_BALANCE.subtract(WalletService.INITIAL_BALANCE).subtract(new BigDecimal("200.00"));
        walletService.executeCredit(user.getId(), nearCapDelta, TransactionCategory.TOP_UP, "CAP-SETUP-" + System.nanoTime(), "setup");

        String capKey = "key_cap_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        // Attempt 500.00 top-up exceeding MAX_BALANCE by 300.00
        PaymentResponse capResp = paymentService.topUp(user.getUsername(), capKey, new BigDecimal("500.00"));
        assertEquals("FAILED", capResp.status(), "FIN-006: wallet-cap violation must produce terminal FAILED status");
    }

    @Test
    void fin007_tradeProposalIgnoresConfiguredMaxQuantityAndApprovesHoldingOverflow() {
        String suffix = "fin007_" + System.nanoTime();
        User user = userRepository.save(new User("Fin007 User", suffix, suffix + "@example.com", "hashedPass123"));
        walletService.createWalletWithInitialBalance(user);
        Stock stock = stockRepository.save(new Stock("F7_" + (System.nanoTime() % 100000), "Fin007 Corp", new BigDecimal("1.00")));

        // 1. Configured stock.order.max-quantity=500 must accept 500 and reject 501
        assertTrue(Boolean.TRUE.equals(
                tradeProposalService.generateProposal(user.getUsername(), stock.getSymbol(), OrderSide.BUY, 500).getIsExecutable()),
                "FIN-007: TradeProposalService must accept quantity=500 when stock.order.max-quantity=500");
        assertThrows(IllegalArgumentException.class, () ->
                tradeProposalService.generateProposal(user.getUsername(), stock.getSymbol(), OrderSide.BUY, 501),
                "FIN-007: TradeProposalService must enforce configured stock.order.max-quantity=500");

        // 2. Existing holding near Integer.MAX_VALUE must mark BUY 10 as non-executable
        holdingRepository.save(new Holding(user, stock, Integer.MAX_VALUE - 5, new BigDecimal("1.000000"), BigDecimal.ZERO));
        var overflowProposal = tradeProposalService.generateProposal(user.getUsername(), stock.getSymbol(), OrderSide.BUY, 10);
        assertFalse(Boolean.TRUE.equals(overflowProposal.getIsExecutable()),
                "FIN-007: BUY resulting in holding quantity > Integer.MAX_VALUE must not be executable");
    }
}
