package com.stocktrading.simulator.service;

import com.stocktrading.simulator.model.Holding;
import com.stocktrading.simulator.model.Stock;
import com.stocktrading.simulator.model.TransactionCategory;
import com.stocktrading.simulator.model.User;
import com.stocktrading.simulator.model.Wallet;
import com.stocktrading.simulator.model.WalletTransaction;
import com.stocktrading.simulator.repository.HoldingRepository;
import com.stocktrading.simulator.repository.StockRepository;
import com.stocktrading.simulator.repository.UserRepository;
import com.stocktrading.simulator.repository.WalletRepository;
import com.stocktrading.simulator.repository.WalletTransactionRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Baseline reproduction of FIN-001, FIN-002, and FIN-003 prior to Batch B fixes.
 * These tests document the exact failing discrepancies on the pre-fix codebase.
 */
@SpringBootTest
@ActiveProfiles("test")
class BatchBDefectReproductionTest {

    @Autowired
    private WalletService walletService;

    @Autowired
    private PortfolioService portfolioService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private WalletRepository walletRepository;

    @Autowired
    private WalletTransactionRepository walletTransactionRepository;

    @Autowired
    private StockRepository stockRepository;

    @Autowired
    private HoldingRepository holdingRepository;

    @Autowired
    private EntityManager entityManager;

    @Test
    void fin001_executeDebit0015_walletDeltaDisagreesWithPersistedLedger() {
        User user = userRepository.save(new User("Fin001 User", "fin001_" + System.nanoTime(), "fin001_" + System.nanoTime() + "@example.com", "hashedPass123"));
        Wallet wallet = walletService.createWalletWithInitialBalance(user);
        BigDecimal before = walletRepository.findById(wallet.getId()).orElseThrow().getBalance();

        WalletTransaction txn = walletService.executeDebit(
                user.getId(),
                new BigDecimal("0.015"),
                TransactionCategory.ADJUSTMENT,
                "FIN001-REPRO-" + System.nanoTime(),
                "FIN-001 reproduction"
        );

        entityManager.clear();
        Wallet afterWallet = walletRepository.findById(wallet.getId()).orElseThrow();
        WalletTransaction persistedTxn = walletTransactionRepository.findById(txn.getId()).orElseThrow();

        BigDecimal walletDelta = before.subtract(afterWallet.getBalance());
        System.out.println("FIN-001 REPRO => walletDelta=" + walletDelta + ", ledgerAmount=" + persistedTxn.getAmount()
                + ", before=" + before + ", after=" + afterWallet.getBalance());
        assertEquals(persistedTxn.getAmount(), walletDelta,
                "FIN-001: wallet balance delta must equal persisted ledger debit amount");
    }

    @Test
    void fin002_sequentialSellsAfterDifferentBuys_overstatesRealizedPnl() {
        User user = userRepository.save(new User("Fin002 User", "fin002_" + System.nanoTime(), "fin002_" + System.nanoTime() + "@example.com", "hashedPass123"));
        Stock stock = stockRepository.save(new Stock("FIN2_" + (System.nanoTime() % 100000), "Fin002 Corp", new BigDecimal("100.01")));

        Holding holding = new Holding(user, stock);
        holding.recordBuy(1, new BigDecimal("100.00"));
        holding.recordBuy(1, new BigDecimal("100.01"));
        holding.recordSell(1, new BigDecimal("100.01"));
        holding.recordSell(1, new BigDecimal("100.01"));
        holdingRepository.save(holding);

        System.out.println("FIN-002 REPRO => totalRealizedPnl=" + holding.getTotalRealizedPnl());
        assertEquals(new BigDecimal("0.01"), holding.getTotalRealizedPnl(),
                "FIN-002: exact realized P&L for BUY 1@100.00 + BUY 1@100.01 - SELL 2@100.01 must be 0.01");
    }

    @Test
    void fin003_largeQuantityWacRounding_understatesInvestedValue() {
        User user = userRepository.save(new User("Fin003 User", "fin003_" + System.nanoTime(), "fin003_" + System.nanoTime() + "@example.com", "hashedPass123"));
        walletService.createWalletWithInitialBalance(user);
        Stock stock = stockRepository.save(new Stock("FIN3_" + (System.nanoTime() % 100000), "Fin003 Corp", new BigDecimal("1.01")));

        Holding holding = new Holding(user, stock);
        holding.recordBuy(99999, new BigDecimal("1.00"));
        holding.recordBuy(1, new BigDecimal("1.01"));
        holdingRepository.save(holding);

        var portfolio = portfolioService.getPortfolio(user.getUsername(), false);
        System.out.println("FIN-003 REPRO => totalInvestedValue=" + portfolio.getTotalInvestedValue()
                + ", avgCost=" + holding.getAverageCost());
        assertEquals(new BigDecimal("100000.01"), portfolio.getTotalInvestedValue(),
                "FIN-003: exact invested value for 99999@1.00 + 1@1.01 must be 100000.01");
    }
}
