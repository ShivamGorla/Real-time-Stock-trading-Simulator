package com.stocktrading.simulator.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stocktrading.simulator.assistant.service.TradeProposalService;
import com.stocktrading.simulator.assistant.tool.TradeProposalTools;
import com.stocktrading.simulator.dto.OrderRequest;
import com.stocktrading.simulator.dto.OrderResponse;
import com.stocktrading.simulator.dto.RegisterRequest;
import com.stocktrading.simulator.exception.OrderRejectedException;
import com.stocktrading.simulator.model.*;
import com.stocktrading.simulator.repository.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles({"test", "demo"})
class BatchFReleaseBlockersTest {

    @Autowired private UserService userService;
    @Autowired private OrderService orderService;
    @Autowired private PortfolioService portfolioService;
    @Autowired private StockService stockService;
    @Autowired private UserRepository userRepository;
    @Autowired private StockRepository stockRepository;
    @Autowired private WalletRepository walletRepository;
    @Autowired private WalletTransactionRepository walletTransactionRepository;
    @Autowired private HoldingRepository holdingRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private TradeRepository tradeRepository;
    @Autowired private ReportService reportService;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void fin004_sellWalletCapOverflow_transitionsToRejectedAndBlocksSameKeyReplay() {
        String uname = "fin004_" + System.nanoTime();
        RegisterRequest reg = new RegisterRequest();
        reg.setName("FIN004 User");
        reg.setUsername(uname);
        reg.setEmail(uname + "@example.com");
        reg.setPassword("Password123!");
        reg.setConfirmPassword("Password123!");
        userService.registerUser(reg);

        User user = userRepository.findByUsername(uname).orElseThrow();
        Stock stock = stockRepository.findAll().stream().findFirst().orElseThrow();

        // Buy 1 share first
        OrderRequest buyReq = new OrderRequest();
        buyReq.setClientOrderId(UUID.randomUUID().toString());
        buyReq.setSymbol(stock.getSymbol());
        buyReq.setQuantity(1);
        OrderResponse buy = orderService.createBuyOrder(uname, buyReq);
        assertEquals(OrderStatus.EXECUTED, buy.getStatus());

        // Set wallet to maximum supported DECIMAL(15,2) ceiling
        Wallet wallet = walletRepository.findByUserId(user.getId()).orElseThrow();
        wallet.setBalance(new BigDecimal("9999999999999.99"));
        walletRepository.saveAndFlush(wallet);

        long tradesBefore = tradeRepository.count();
        long txnsBefore = walletTransactionRepository.count();
        int qtyBefore = holdingRepository.findByUserIdAndStockId(user.getId(), stock.getId()).orElseThrow().getQuantity();
        assertEquals(1, qtyBefore);

        String sellKey = UUID.randomUUID().toString();
        OrderRequest sellReq = new OrderRequest();
        sellReq.setClientOrderId(sellKey);
        sellReq.setSymbol(stock.getSymbol());
        sellReq.setQuantity(1);
        OrderRejectedException ex = assertThrows(OrderRejectedException.class,
                () -> orderService.createSellOrder(uname, sellReq));
        assertTrue(ex.getMessage().contains("maximum allowed limit"));

        Order persistedSell = orderRepository.findByUserAndClientOrderId(user, sellKey).orElseThrow();
        assertEquals(OrderStatus.REJECTED, persistedSell.getStatus());
        assertEquals(tradesBefore, tradeRepository.count());
        assertEquals(txnsBefore, walletTransactionRepository.count());
        assertEquals(1, holdingRepository.findByUserIdAndStockId(user.getId(), stock.getId()).orElseThrow().getQuantity());
        assertEquals(new BigDecimal("9999999999999.99"), walletRepository.findByUserId(user.getId()).orElseThrow().getBalance());

        // Free wallet headroom; same-key replay must remain REJECTED
        wallet = walletRepository.findByUserId(user.getId()).orElseThrow();
        wallet.setBalance(new BigDecimal("1000.00"));
        walletRepository.saveAndFlush(wallet);

        assertThrows(OrderRejectedException.class,
                () -> orderService.createSellOrder(uname, sellReq));

        // New clientOrderId succeeds cleanly
        OrderRequest freshSellReq = new OrderRequest();
        freshSellReq.setClientOrderId(UUID.randomUUID().toString());
        freshSellReq.setSymbol(stock.getSymbol());
        freshSellReq.setQuantity(1);
        OrderResponse freshSell = orderService.createSellOrder(uname, freshSellReq);
        assertEquals(OrderStatus.EXECUTED, freshSell.getStatus());
        assertEquals(0, holdingRepository.findByUserIdAndStockId(user.getId(), stock.getId()).orElseThrow().getQuantity());
    }

    @Test
    @SuppressWarnings("unchecked")
    void fin007_tradeProposalToolSchemaMatchesConfiguredLimits() {
        for (int limit : new int[]{100_000, 500, 250}) {
            TradeProposalService svc = new TradeProposalService(stockService, null, portfolioService, limit);
            TradeProposalTools tools = new TradeProposalTools(svc, objectMapper);
            Map<String, Object> params = (Map<String, Object>) tools.getToolDefinition().getFunction().getParameters();
            Map<String, Object> props = (Map<String, Object>) params.get("properties");
            Map<String, Object> qtySchema = (Map<String, Object>) props.get("quantity");
            assertEquals(limit, qtySchema.get("maximum"));
            assertTrue(String.valueOf(qtySchema.get("description")).contains(String.valueOf(limit)));
        }
    }

    @Test
    void pdfReportBuilder_preservesFullUtcTimestampWithoutTruncation() throws Exception {
        String ts = ReportService.STAMP.format(Instant.parse("2026-12-12T08:17:47Z"));
        byte[] pdf = PdfReportBuilder.build(
                "Trading history",
                "User: testuser",
                List.of("Date (UTC)", "Symbol", "Side", "Quantity", "Price", "Total"),
                List.of(List.of(ts, "INFY", "BUY", "10", "1540.00", "15400.00"))
        );
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            String extracted = new PDFTextStripper().getText(doc);
            assertTrue(extracted.contains(ts), "Expected full timestamp '" + ts + "' in PDF text, got:\n" + extracted);
            assertFalse(extracted.contains("2026-12-12 08:1..."));
        }

        // 10,000-row stress export preserves full timestamp precision and readable pagination
        List<List<String>> tenThousandRows = java.util.Collections.nCopies(
                10_000, List.of(ts, "INFY", "BUY", "10", "1540.00", "15400.00"));
        byte[] largePdf = PdfReportBuilder.build(
                "Trading history",
                "User: stress",
                List.of("Date (UTC)", "Symbol", "Side", "Quantity", "Price", "Total"),
                tenThousandRows
        );
        try (PDDocument doc = Loader.loadPDF(largePdf)) {
            assertEquals(223, doc.getNumberOfPages());
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(223);
            stripper.setEndPage(223);
            String lastPageText = stripper.getText(doc);
            assertTrue(lastPageText.contains(ts));
            assertFalse(lastPageText.contains("2026-12-12 08:1..."));
        }
    }
}
