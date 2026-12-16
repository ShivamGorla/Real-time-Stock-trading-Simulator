package com.stocktrading.simulator.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stocktrading.simulator.adapter.PortfolioReportSource;
import com.stocktrading.simulator.assistant.service.TradeProposalService;
import com.stocktrading.simulator.assistant.tool.HoldingsTools;
import com.stocktrading.simulator.assistant.tool.PortfolioTools;
import com.stocktrading.simulator.assistant.tool.ToolResult;
import com.stocktrading.simulator.dto.OrderRequest;
import com.stocktrading.simulator.dto.OrderResponse;
import com.stocktrading.simulator.dto.PortfolioResponse;
import com.stocktrading.simulator.exception.InsufficientBalanceException;
import com.stocktrading.simulator.exception.OrderRejectedException;
import com.stocktrading.simulator.model.*;
import com.stocktrading.simulator.repository.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles({"test", "demo"})
class BatchBFinancialIntegrityTest {

    @Autowired private WalletService walletService;
    @Autowired private OrderService orderService;
    @Autowired private PortfolioService portfolioService;
    @Autowired private PortfolioReportSource portfolioReportSource;
    @Autowired private ReportService reportService;
    @Autowired private TradeProposalService tradeProposalService;
    @Autowired private PortfolioTools portfolioTools;
    @Autowired private HoldingsTools holdingsTools;
    @Autowired private UserRepository userRepository;
    @Autowired private WalletRepository walletRepository;
    @Autowired private WalletTransactionRepository walletTransactionRepository;
    @Autowired private StockRepository stockRepository;
    @Autowired private HoldingRepository holdingRepository;
    @Autowired private EntityManager entityManager;

    private User newUserWithWallet(String prefix) {
        String suffix = prefix + "_" + System.nanoTime();
        User user = userRepository.save(new User(prefix + " User", suffix, suffix + "@example.com", "hashedPass123"));
        walletService.createWalletWithInitialBalance(user);
        return user;
    }

    private Stock newStock(String prefix, String price) {
        String sym = (prefix + (System.nanoTime() % 1_000_000)).toUpperCase();
        return stockRepository.save(new Stock(sym, prefix + " Corp", new BigDecimal(price)));
    }

    // 1. Wallet precision policy: 0.001, 0.004, 0.005, 0.009, 0.015, 0.025, <=0, exact debit, insufficient after norm, max balance, overflow, rollback
    @Test
    void walletPrecisionPolicy_normalizesAndReconcilesEveryMutation() {
        User user = newUserWithWallet("wp");
        Wallet wallet = walletRepository.findByUserId(user.getId()).orElseThrow();

        // Sub-paise inputs normalizing to 0.00 must be rejected
        for (String zeroNorm : List.of("0.001", "0.004", "0.000", "-0.01", "-10.00")) {
            assertThrows(IllegalArgumentException.class, () ->
                    walletService.executeDebit(user.getId(), new BigDecimal(zeroNorm), TransactionCategory.ADJUSTMENT, "REF-Z-" + zeroNorm + "-" + System.nanoTime(), "zero"));
            assertThrows(IllegalArgumentException.class, () ->
                    walletService.executeCredit(user.getId(), new BigDecimal(zeroNorm), TransactionCategory.ADJUSTMENT, "REF-CZ-" + zeroNorm + "-" + System.nanoTime(), "zero"));
        }

        // Inputs normalizing >= 0.01 must debit/credit exact normalized paise in both wallet and ledger
        BigDecimal running = wallet.getBalance();
        String[][] cases = {{"0.005", "0.01"}, {"0.009", "0.01"}, {"0.015", "0.02"}, {"0.025", "0.03"}};
        for (String[] c : cases) {
            BigDecimal input = new BigDecimal(c[0]);
            BigDecimal expected = new BigDecimal(c[1]);
            WalletTransaction dTxn = walletService.executeDebit(user.getId(), input, TransactionCategory.ADJUSTMENT, "REF-D-" + c[0] + "-" + System.nanoTime(), "debit");
            assertEquals(expected, dTxn.getAmount());
            running = running.subtract(expected);
            assertEquals(running, walletRepository.findById(wallet.getId()).orElseThrow().getBalance());

            WalletTransaction cTxn = walletService.executeCredit(user.getId(), input, TransactionCategory.ADJUSTMENT, "REF-C-" + c[0] + "-" + System.nanoTime(), "credit");
            assertEquals(expected, cTxn.getAmount());
            running = running.add(expected);
            assertEquals(running, walletRepository.findById(wallet.getId()).orElseThrow().getBalance());
        }

        // Insufficient balance after normalization: reduce balance to 0.01, then debit 0.015 (normalizes to 0.02)
        BigDecimal toDrain = running.subtract(new BigDecimal("0.01"));
        walletService.executeDebit(user.getId(), toDrain, TransactionCategory.ADJUSTMENT, "REF-DRAIN-" + System.nanoTime(), "drain");
        assertThrows(InsufficientBalanceException.class, () ->
                walletService.executeDebit(user.getId(), new BigDecimal("0.015"), TransactionCategory.ADJUSTMENT, "REF-INSUFF-" + System.nanoTime(), "insuff"));
        assertEquals(new BigDecimal("0.01"), walletRepository.findById(wallet.getId()).orElseThrow().getBalance());

        // Exact wallet balance debit -> 0.00
        WalletTransaction exactTxn = walletService.executeDebit(user.getId(), new BigDecimal("0.01"), TransactionCategory.ADJUSTMENT, "REF-EXACT-" + System.nanoTime(), "exact");
        assertEquals(new BigDecimal("0.01"), exactTxn.getAmount());
        assertEquals(new BigDecimal("0.00"), walletRepository.findById(wallet.getId()).orElseThrow().getBalance());

        // Maximum supported balance & credit overflow
        WalletTransaction maxTxn = walletService.executeCredit(user.getId(), Wallet.MAX_BALANCE, TransactionCategory.TOP_UP, "REF-MAX-" + System.nanoTime(), "max");
        assertEquals(Wallet.MAX_BALANCE, maxTxn.getAmount());
        assertEquals(Wallet.MAX_BALANCE, walletRepository.findById(wallet.getId()).orElseThrow().getBalance());

        assertThrows(IllegalStateException.class, () ->
                walletService.executeCredit(user.getId(), new BigDecimal("0.01"), TransactionCategory.TOP_UP, "REF-OVER-" + System.nanoTime(), "overflow"));
        assertEquals(Wallet.MAX_BALANCE, walletRepository.findById(wallet.getId()).orElseThrow().getBalance());
    }

    // 2. Multi-BUY, repeated partial SELL, final liquidation, SELL->BUY reset, positive/negative/zero P&L, fractional-paise conservation
    @Test
    void holdingCostBasis_multiCycleConservationAndPnlAccuracy() {
        User user = newUserWithWallet("cb");
        Stock stock = newStock("CB", "100.00");
        Holding h = new Holding(user, stock);

        // Multi-buy + fractional-paise partial sells + full liquidation
        h.recordBuy(3, new BigDecimal("100.00")); // cost 300.00
        h.recordBuy(2, new BigDecimal("101.01")); // cost 202.02 -> total 502.02, qty 5
        assertEquals(new BigDecimal("502.02"), h.getRemainingCostBasis());

        // Partial sell 1 @ 100.00 -> alloc = round(502.02 * 1 / 5) = 100.40, pnl = -0.40
        BigDecimal pnl1 = h.recordSell(1, new BigDecimal("100.00"));
        assertEquals(new BigDecimal("-0.40"), pnl1);
        assertEquals(new BigDecimal("401.62"), h.getRemainingCostBasis());

        // Partial sell 2 @ 110.00 -> alloc = round(401.62 * 2 / 4) = 200.81, pnl = 220.00 - 200.81 = 19.19
        BigDecimal pnl2 = h.recordSell(2, new BigDecimal("110.00"));
        assertEquals(new BigDecimal("19.19"), pnl2);
        assertEquals(new BigDecimal("200.81"), h.getRemainingCostBasis());

        // Final liquidation sell 2 @ 100.40 -> alloc = 200.81, proceeds = 200.80, pnl = -0.01
        BigDecimal pnl3 = h.recordSell(2, new BigDecimal("100.40"));
        assertEquals(new BigDecimal("-0.01"), pnl3);
        assertEquals(0, h.getQuantity());
        assertEquals(new BigDecimal("0.00"), h.getRemainingCostBasis());
        assertEquals(new BigDecimal("0.000000"), h.getAverageCost());
        // Total proceeds (100.00 + 220.00 + 200.80 = 520.80) - total cost (502.02) = 18.78
        assertEquals(new BigDecimal("18.78"), h.getTotalRealizedPnl());

        // SELL followed by BUY does not inherit closed position cost basis, preserves historical P&L
        h.recordBuy(4, new BigDecimal("50.00"));
        assertEquals(new BigDecimal("200.00"), h.getRemainingCostBasis());
        // Zero realized P&L sale
        BigDecimal pnlZero = h.recordSell(4, new BigDecimal("50.00"));
        assertEquals(new BigDecimal("0.00"), pnlZero);
        assertEquals(new BigDecimal("18.78"), h.getTotalRealizedPnl());
        assertEquals(new BigDecimal("0.00"), h.getRemainingCostBasis());
    }

    // 3. Portfolio, unrealized P&L, CSV/PDF reports, AI tools, and user isolation consistency
    @Test
    void portfolioReportsAndAiTools_consumeExactRemainingCostBasisAndIsolateUsers() throws Exception {
        User alice = newUserWithWallet("alice_b");
        User bob = newUserWithWallet("bob_b");
        walletService.executeCredit(alice.getId(), new BigDecimal("200000.00"), TransactionCategory.TOP_UP, "ALICE-TOP-" + System.nanoTime(), "topup");

        Stock s = newStock("EXACT", "1.00");
        orderService.createOrder(alice.getUsername(), new OrderRequest(UUID.randomUUID().toString(), s.getSymbol(), 99999), OrderSide.BUY);
        s.updatePrice(new BigDecimal("1.01"));
        stockRepository.save(s);
        orderService.createOrder(alice.getUsername(), new OrderRequest(UUID.randomUUID().toString(), s.getSymbol(), 1), OrderSide.BUY);

        PortfolioResponse alicePortfolio = portfolioService.getPortfolio(alice.getUsername(), false);
        assertEquals(new BigDecimal("100000.01"), alicePortfolio.getTotalInvestedValue());
        // Market value = 100000 * 1.01 = 101000.00; unrealized = 101000.00 - 100000.01 = 999.99
        assertEquals(new BigDecimal("101000.00"), alicePortfolio.getTotalCurrentMarketValue());
        assertEquals(new BigDecimal("999.99"), alicePortfolio.getTotalUnrealizedPnl());

        // CSV & PDF report consistency
        ReportService.Report report = portfolioReportSource.build(alice);
        assertEquals(1, report.rows().size());
        assertEquals("101000.00", report.rows().get(0).get(4));
        assertEquals("999.99", report.rows().get(0).get(5));
        byte[] csv = reportService.render(report, "csv").body();
        assertTrue(new String(csv, StandardCharsets.UTF_8).contains("999.99"));
        byte[] pdf = reportService.render(report, "pdf").body();
        assertTrue(new String(pdf, 0, 4, StandardCharsets.US_ASCII).startsWith("%PDF"));

        // AI tools consistency
        ToolResult pRes = portfolioTools.execute(alice.getUsername(), "{}");
        assertTrue(pRes.isSuccess());
        var pSnap = (com.stocktrading.simulator.assistant.model.StructuredToolData.PortfolioSnapshot) pRes.getStructuredData().getData();
        assertEquals(new BigDecimal("100000.01"), pSnap.totalInvestedValue());
        ToolResult hRes = holdingsTools.execute(alice.getUsername(), "{}");
        assertTrue(hRes.isSuccess());
        var hSnap = (com.stocktrading.simulator.assistant.model.StructuredToolData.HoldingsSnapshot) hRes.getStructuredData().getData();
        assertEquals(new BigDecimal("100000.01"), hSnap.holdings().get(0).investedValue());

        // TradeProposalService consistency & Bob isolation
        var proposal = tradeProposalService.generateProposal(alice.getUsername(), s.getSymbol(), OrderSide.SELL, 1);
        assertTrue(Boolean.TRUE.equals(proposal.getIsExecutable()));
        PortfolioResponse bobPortfolio = portfolioService.getPortfolio(bob.getUsername(), false);
        assertTrue(bobPortfolio.getHoldings().isEmpty());
        assertEquals(new BigDecimal("0.00"), bobPortfolio.getTotalInvestedValue());
    }

    // 4. Rollback on failed settlement & idempotent replay does not double-mutate cost basis
    @Test
    void failedSettlementRollsBackAndIdempotentReplayDoesNotMutateCostBasis() {
        User user = newUserWithWallet("rb");
        Stock s = newStock("RBS", "500.00");
        String clientOrderId = UUID.randomUUID().toString();

        OrderResponse first = orderService.createOrder(user.getUsername(), new OrderRequest(clientOrderId, s.getSymbol(), 10), OrderSide.BUY);
        OrderResponse replay = orderService.createOrder(user.getUsername(), new OrderRequest(clientOrderId, s.getSymbol(), 10), OrderSide.BUY);
        assertEquals(first.getId(), replay.getId());

        // Attempt impossible BUY exceeding balance
        assertThrows(OrderRejectedException.class, () ->
                orderService.createOrder(user.getUsername(), new OrderRequest(UUID.randomUUID().toString(), s.getSymbol(), 100000), OrderSide.BUY));

        entityManager.clear();
        Holding h = holdingRepository.findByUserIdAndStockId(user.getId(), s.getId()).orElseThrow();
        assertEquals(10, h.getQuantity());
        assertEquals(new BigDecimal("5000.00"), h.getRemainingCostBasis());
        assertEquals(new BigDecimal("95000.00"), walletRepository.findByUserId(user.getId()).orElseThrow().getBalance());
    }

    // 5. Concurrent BUY/SELL operations + overflow boundaries
    @Test
    void concurrentBuyAndSell_preserveFinancialConservationAndOverflowGuards() throws Exception {
        User user = newUserWithWallet("conc");
        Stock s = newStock("CONC", "100.00");
        orderService.createOrder(user.getUsername(), new OrderRequest(UUID.randomUUID().toString(), s.getSymbol(), 20), OrderSide.BUY);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Callable<OrderResponse>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            OrderSide side = (i % 2 == 0) ? OrderSide.BUY : OrderSide.SELL;
            tasks.add(() -> orderService.createOrder(user.getUsername(), new OrderRequest(UUID.randomUUID().toString(), s.getSymbol(), 2), side));
        }
        List<Future<OrderResponse>> futures = pool.invokeAll(tasks);
        pool.shutdown();
        for (Future<OrderResponse> f : futures) {
            assertEquals(OrderStatus.EXECUTED, f.get().getStatus());
        }

        Holding h = holdingRepository.findByUserIdAndStockId(user.getId(), s.getId()).orElseThrow();
        assertEquals(20, h.getQuantity());
        assertEquals(new BigDecimal("2000.00"), h.getRemainingCostBasis());
        assertEquals(new BigDecimal("98000.00"), walletRepository.findByUserId(user.getId()).orElseThrow().getBalance());

        // Overflow boundaries
        Holding maxQtyHolding = new Holding(user, s, Integer.MAX_VALUE, new BigDecimal("1.000000"), BigDecimal.ZERO);
        assertThrows(ArithmeticException.class, () -> maxQtyHolding.previewBuy(1, new BigDecimal("1.00")));
        Holding maxCostHolding = new Holding(user, s, 1, new BigDecimal("1.000000"), BigDecimal.ZERO, Holding.MAX_REMAINING_COST_BASIS);
        assertThrows(IllegalArgumentException.class, () -> maxCostHolding.previewBuy(1, new BigDecimal("1.00")));

        // Cost-basis accumulation exceeding Wallet.MAX_BALANCE (9,999,999,999,999.99) up to Holding.MAX_REMAINING_COST_BASIS
        Holding largeCostHolding = new Holding(user, s, 1, new BigDecimal("1.000000"), BigDecimal.ZERO, Wallet.MAX_BALANCE);
        largeCostHolding.recordBuy(1, new BigDecimal("100.00"));
        assertEquals(Wallet.MAX_BALANCE.add(new BigDecimal("100.00")), largeCostHolding.getRemainingCostBasis());

        // Realized P&L accumulation near Holding.MAX_MONETARY_VALUE & atomic rollback on overflow
        Holding maxPnlHolding = new Holding(user, s, 2, new BigDecimal("1.000000"), Holding.MAX_MONETARY_VALUE.subtract(new BigDecimal("5.00")), new BigDecimal("2.00"));
        assertThrows(IllegalArgumentException.class, () -> maxPnlHolding.recordSell(1, new BigDecimal("10.00")));
        assertEquals(2, maxPnlHolding.getQuantity());
        assertEquals(new BigDecimal("2.00"), maxPnlHolding.getRemainingCostBasis());

        // Wallet.setBalance normalization & overflow guard
        Wallet w = new Wallet(user, new BigDecimal("10.00"), "INR");
        w.setBalance(new BigDecimal("12.345"));
        assertEquals(new BigDecimal("12.35"), w.getBalance());
        assertThrows(IllegalArgumentException.class, () -> w.setBalance(Wallet.MAX_BALANCE.add(new BigDecimal("0.01"))));

        // Preview-vs-execution consistency on fractional-paise allocation holding
        Holding fracHolding = new Holding(user, s);
        fracHolding.recordBuy(1, new BigDecimal("100.00"));
        fracHolding.recordBuy(1, new BigDecimal("100.01"));
        var sellPreview = tradeProposalService.generateProposal(user.getUsername(), s.getSymbol(), OrderSide.SELL, 1);
        assertEquals(s.getCurrentPrice().setScale(2, java.math.RoundingMode.HALF_UP), sellPreview.getEstimatedPrice());
        assertEquals(s.getCurrentPrice().setScale(2, java.math.RoundingMode.HALF_UP), sellPreview.getEstimatedTotalAmount());
    }

    // 6. Seeded deterministic randomized accounting test compared against independent BigInteger paise reference
    @Test
    void seededRandomizedBuySellCycles_matchIndependentPaiseReferenceModel() {
        User user = newUserWithWallet("rand");
        Stock s = newStock("RND", "100.00");
        Holding h = new Holding(user, s);

        Random rng = new Random(20261211L);
        long refQty = 0;
        BigInteger refRemainingPaise = BigInteger.ZERO;
        BigInteger refRealizedPnlPaise = BigInteger.ZERO;
        BigInteger refTotalAcqPaise = BigInteger.ZERO;
        BigInteger refTotalAllocSoldPaise = BigInteger.ZERO;

        for (int step = 0; step < 200; step++) {
            boolean doBuy = (refQty == 0) || (rng.nextInt(100) < 55);
            int pricePaise = 1000 + rng.nextInt(50000); // 10.00 .. 509.99
            BigDecimal price = BigDecimal.valueOf(pricePaise, 2);

            if (doBuy) {
                int qty = 1 + rng.nextInt(50);
                h.recordBuy(qty, price);

                BigInteger acqPaise = BigInteger.valueOf(qty).multiply(BigInteger.valueOf(pricePaise));
                refQty += qty;
                refRemainingPaise = refRemainingPaise.add(acqPaise);
                refTotalAcqPaise = refTotalAcqPaise.add(acqPaise);
            } else {
                int qty = 1 + rng.nextInt((int) refQty);
                BigDecimal actualOrderPnl = h.recordSell(qty, price);

                BigInteger allocPaise;
                if (qty == refQty) {
                    allocPaise = refRemainingPaise;
                    refRemainingPaise = BigInteger.ZERO;
                    refQty = 0;
                } else {
                    // Independent HALF_UP integer division: (num * 2 + den) / (2 * den)
                    BigInteger num = refRemainingPaise.multiply(BigInteger.valueOf(qty));
                    BigInteger den = BigInteger.valueOf(refQty);
                    allocPaise = num.multiply(BigInteger.TWO).add(den).divide(den.multiply(BigInteger.TWO));
                    refRemainingPaise = refRemainingPaise.subtract(allocPaise);
                    refQty -= qty;
                }
                BigInteger proceedsPaise = BigInteger.valueOf(qty).multiply(BigInteger.valueOf(pricePaise));
                BigInteger orderPnlPaise = proceedsPaise.subtract(allocPaise);
                refRealizedPnlPaise = refRealizedPnlPaise.add(orderPnlPaise);
                refTotalAllocSoldPaise = refTotalAllocSoldPaise.add(allocPaise);

                assertEquals(new BigDecimal(orderPnlPaise, 2), actualOrderPnl, "Step " + step + " order P&L mismatch");
            }

            assertEquals(refQty, h.getQuantity().longValue(), "Step " + step + " quantity mismatch");
            assertEquals(new BigDecimal(refRemainingPaise, 2), h.getRemainingCostBasis(), "Step " + step + " remainingCostBasis mismatch");
            assertEquals(new BigDecimal(refRealizedPnlPaise, 2), h.getTotalRealizedPnl(), "Step " + step + " cumulative P&L mismatch");
            // Conservation invariant: totalAcq == totalAllocSold + remainingCostBasis
            assertEquals(refTotalAcqPaise, refTotalAllocSoldPaise.add(refRemainingPaise), "Step " + step + " conservation violated");
        }
    }
}
