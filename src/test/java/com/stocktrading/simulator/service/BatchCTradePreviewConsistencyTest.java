package com.stocktrading.simulator.service;

import com.stocktrading.simulator.assistant.service.TradeProposalService;
import com.stocktrading.simulator.dto.OrderRequest;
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

@SpringBootTest
@ActiveProfiles({"test", "demo"})
@TestPropertySource(properties = {"stock.order.max-quantity=250"})
class BatchCTradePreviewConsistencyTest {

    @Autowired private TradeProposalService tradeProposalService;
    @Autowired private OrderService orderService;
    @Autowired private WalletService walletService;
    @Autowired private PortfolioService portfolioService;
    @Autowired private StockService stockService;
    @Autowired private UserRepository userRepository;
    @Autowired private WalletRepository walletRepository;
    @Autowired private WalletTransactionRepository walletTransactionRepository;
    @Autowired private StockRepository stockRepository;
    @Autowired private HoldingRepository holdingRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private TradeRepository tradeRepository;

    @Test
    void tradeProposal_enforcesConfiguredLimitsHoldingOverflowWalletCapAndReadOnly() {
        String sfx = "tp_" + System.nanoTime();
        User user = userRepository.save(new User("TP User", sfx, sfx + "@example.com", "hashedPass123"));
        walletService.createWalletWithInitialBalance(user);
        Stock stock = stockRepository.save(new Stock("TP_" + (System.nanoTime() % 100000), "TP Corp", new BigDecimal("10.00")));

        // 1 & 2 & 3 & 4: Default 100000 vs custom configured 250
        assertEquals(250, tradeProposalService.getMaxQuantity());
        TradeProposalService defaultService = new TradeProposalService(stockService, walletService, portfolioService);
        assertEquals(100_000, defaultService.getMaxQuantity());
        assertThrows(IllegalArgumentException.class, () -> new TradeProposalService(stockService, walletService, portfolioService, 0));

        assertTrue(Boolean.TRUE.equals(tradeProposalService.generateProposal(user.getUsername(), stock.getSymbol(), OrderSide.BUY, 250).getIsExecutable()));
        assertThrows(IllegalArgumentException.class, () -> tradeProposalService.generateProposal(user.getUsername(), stock.getSymbol(), OrderSide.BUY, 251));

        // 5: Zero and negative quantity
        assertThrows(IllegalArgumentException.class, () -> tradeProposalService.generateProposal(user.getUsername(), stock.getSymbol(), OrderSide.BUY, 0));
        assertThrows(IllegalArgumentException.class, () -> tradeProposalService.generateProposal(user.getUsername(), stock.getSymbol(), OrderSide.BUY, -5));

        // 6 & 7: BUY resulting holding quantity == Integer.MAX_VALUE (executable) vs > Integer.MAX_VALUE (non-executable)
        Holding h = holdingRepository.save(new Holding(user, stock, Integer.MAX_VALUE - 5, new BigDecimal("10.000000"), BigDecimal.ZERO));
        assertTrue(Boolean.TRUE.equals(tradeProposalService.generateProposal(user.getUsername(), stock.getSymbol(), OrderSide.BUY, 5).getIsExecutable()));
        var overHold = tradeProposalService.generateProposal(user.getUsername(), stock.getSymbol(), OrderSide.BUY, 6);
        assertFalse(Boolean.TRUE.equals(overHold.getIsExecutable()));
        assertTrue(overHold.getValidationMessage().toLowerCase().contains("maximum"));

        // 8: Insufficient wallet balance
        Stock expensive = stockRepository.save(new Stock("EXP_" + (System.nanoTime() % 100000), "Expensive Corp", new BigDecimal("1000.00")));
        var noFunds = tradeProposalService.generateProposal(user.getUsername(), expensive.getSymbol(), OrderSide.BUY, 200);
        assertFalse(Boolean.TRUE.equals(noFunds.getIsExecutable()));
        assertEquals(new BigDecimal("200000.00"), noFunds.getEstimatedTotalAmount());

        // 9: Insufficient shares
        var noShares = tradeProposalService.generateProposal(user.getUsername(), expensive.getSymbol(), OrderSide.SELL, 1);
        assertFalse(Boolean.TRUE.equals(noShares.getIsExecutable()));

        // 10 & 11: SELL proceeds at exact Wallet.MAX_BALANCE vs +0.01 paise over cap
        BigDecimal nearCap = Wallet.MAX_BALANCE.subtract(WalletService.INITIAL_BALANCE).subtract(new BigDecimal("100.00"));
        walletService.executeCredit(user.getId(), nearCap, TransactionCategory.TOP_UP, "TP-CAP-" + System.nanoTime(), "cap");
        Stock capStock = stockRepository.save(new Stock("CAP_" + (System.nanoTime() % 100000), "Cap Corp", new BigDecimal("100.00")));
        holdingRepository.save(new Holding(user, capStock, 10, new BigDecimal("100.000000"), BigDecimal.ZERO));
        assertTrue(Boolean.TRUE.equals(tradeProposalService.generateProposal(user.getUsername(), capStock.getSymbol(), OrderSide.SELL, 1).getIsExecutable()));
        capStock.updatePrice(new BigDecimal("100.01"));
        stockRepository.save(capStock);
        assertFalse(Boolean.TRUE.equals(tradeProposalService.generateProposal(user.getUsername(), capStock.getSymbol(), OrderSide.SELL, 1).getIsExecutable()));

        // 13: Preview-vs-order quantity consistency (251 rejected by both)
        assertThrows(IllegalArgumentException.class, () ->
                orderService.createOrder(user.getUsername(), new OrderRequest(UUID.randomUUID().toString(), stock.getSymbol(), 251), OrderSide.BUY));

        // 15: Zero DB mutations across all preview calls
        assertEquals(0, orderRepository.count());
        assertEquals(0, tradeRepository.count());
    }
}
