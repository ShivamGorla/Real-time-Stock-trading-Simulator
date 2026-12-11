package com.stocktrading.simulator.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stocktrading.simulator.assistant.client.LlmClient;
import com.stocktrading.simulator.assistant.client.model.*;
import com.stocktrading.simulator.assistant.config.AssistantProperties;
import com.stocktrading.simulator.assistant.model.AgentResponse;
import com.stocktrading.simulator.assistant.model.StructuredToolData;
import com.stocktrading.simulator.assistant.tool.AssistantTool;
import com.stocktrading.simulator.assistant.tool.ToolRegistry;
import com.stocktrading.simulator.assistant.tool.ToolResult;
import com.stocktrading.simulator.dto.OrderRequest;
import com.stocktrading.simulator.dto.OrderResponse;
import com.stocktrading.simulator.dto.RegisterRequest;
import com.stocktrading.simulator.model.User;
import com.stocktrading.simulator.repository.*;
import com.stocktrading.simulator.service.OrderExecutionService;
import com.stocktrading.simulator.service.OrderService;
import com.stocktrading.simulator.service.StockService;
import com.stocktrading.simulator.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Authoritative Structured Assistant Response Tests")
class StructuredAssistantResponseTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private AssistantProperties assistantProperties;
    @Autowired private TradingAgentService tradingAgentService;
    @Autowired private ConversationService conversationService;
    @Autowired private UserService userService;
    @Autowired private StockService stockService;
    @Autowired private OrderService orderService;
    @Autowired private OrderExecutionService orderExecutionService;
    @Autowired private UserRepository userRepository;
    @Autowired private WalletRepository walletRepository;
    @Autowired private WalletTransactionRepository walletTransactionRepository;
    @Autowired private PaymentTransactionRepository paymentTransactionRepository;
    @Autowired private AuthTokenRepository authTokenRepository;
    @Autowired private HoldingRepository holdingRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private TradeRepository tradeRepository;
    @Autowired private StockPriceHistoryRepository historyRepository;
    @Autowired private StockRepository stockRepository;
    @Autowired private ObjectMapper objectMapper;

    @MockitoBean
    private LlmClient llmClient;

    private User alice;

    @BeforeEach
    void setUp() {
        cleanup();
        reset(llmClient);
        assistantProperties.setEnabled(true);
        when(llmClient.isEnabled()).thenReturn(true);
        stockService.createStockIfAbsent("INFY", "Infosys Limited", new BigDecimal("1500.00"));
        alice = registerUser("Alice", "alice", "alice@example.com");
        registerUser("Bob", "bob", "bob@example.com");
    }

    @AfterEach
    void tearDown() {
        assistantProperties.setEnabled(false);
        cleanup();
    }

    private User registerUser(String name, String username, String email) {
        RegisterRequest req = new RegisterRequest();
        req.setName(name);
        req.setUsername(username);
        req.setEmail(email);
        req.setPassword("Password123!");
        req.setConfirmPassword("Password123!");
        userService.registerUser(req);
        return userRepository.findByUsername(username).orElseThrow();
    }

    private void cleanup() {
        conversationService.clear();
        tradeRepository.deleteAll();
        orderRepository.deleteAll();
        holdingRepository.deleteAll();
        paymentTransactionRepository.deleteAll();
        walletTransactionRepository.deleteAll();
        walletRepository.deleteAll();
        authTokenRepository.deleteAll();
        userRepository.deleteAll();
        historyRepository.deleteAll();
        stockRepository.deleteAll();
    }

    private ChatCompletionResponse toolTurn(ToolCall... calls) {
        ChatMessage msg = new ChatMessage("assistant", null);
        msg.setToolCalls(List.of(calls));
        return new ChatCompletionResponse("id-1", "model", List.of(new Choice(0, msg, "tool_calls")), null);
    }

    private ChatCompletionResponse textTurn(String text) {
        return new ChatCompletionResponse("id-2", "model", List.of(new Choice(0, ChatMessage.assistant(text), "stop")), null);
    }

    private ToolCall tc(String id, String name, String argsJson) {
        return new ToolCall(id, "function", new FunctionCall(name, argsJson));
    }

    @Test
    void allSixToolsReturnAuthoritativeStructuredDataAndNoMutations() throws Exception {
        OrderResponse pending = orderService.createBuyOrder("alice", new OrderRequest(UUID.randomUUID().toString(), "INFY", 2));
        orderExecutionService.executeOrder(pending.getId(), "alice");
        BigDecimal balanceBefore = walletRepository.findByUser(alice).orElseThrow().getBalance();

        when(llmClient.chatCompletion(any()))
                .thenReturn(toolTurn(
                        tc("c1", "get_wallet_balance", "{}"),
                        tc("c2", "get_portfolio", "{}"),
                        tc("c3", "get_holdings", "{}"),
                        tc("c4", "get_order_history", "{\"page\":0,\"size\":10}"),
                        tc("c5", "get_stock_information", "{\"symbol\":\"INFY\"}"),
                        tc("c6", "preview_trade_proposal", "{\"symbol\":\"INFY\",\"side\":\"BUY\",\"quantity\":2}")
                ))
                .thenReturn(textTurn("Deliberately wrong prose: total is ₹99,999.00"));

        mockMvc.perform(post("/api/assistant/chat")
                        .with(user("alice"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Check everything and preview 2 INFY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.structuredData.length()").value(6))
                .andExpect(jsonPath("$.structuredData[0].kind").value("WALLET_BALANCE"))
                .andExpect(jsonPath("$.structuredData[0].data.balance").value("97000.00"))
                .andExpect(jsonPath("$.structuredData[1].kind").value("PORTFOLIO_SUMMARY"))
                .andExpect(jsonPath("$.structuredData[2].kind").value("HOLDINGS"))
                .andExpect(jsonPath("$.structuredData[3].kind").value("ORDER_HISTORY"))
                .andExpect(jsonPath("$.structuredData[4].kind").value("STOCK_INFORMATION"))
                .andExpect(jsonPath("$.structuredData[4].data.currentPrice").value("1500.00"))
                .andExpect(jsonPath("$.structuredData[5].kind").value("TRADE_PREVIEW"))
                .andExpect(jsonPath("$.structuredData[5].data.estimatedPrice").value("1500.00"))
                .andExpect(jsonPath("$.structuredData[5].data.estimatedTotalAmount").value("3000.00"))
                .andExpect(jsonPath("$.structuredData[5].data.executable").value(true));

        assertThat(walletRepository.findByUser(alice).orElseThrow().getBalance())
                .isEqualByComparingTo(balanceBefore);
    }

    @Test
    void failedToolCallsAreExcludedFromStructuredData() {
        when(llmClient.chatCompletion(any()))
                .thenReturn(toolTurn(
                        tc("c1", "get_stock_information", "{\"symbol\":\"MISSING\"}"),
                        tc("c2", "get_wallet_balance", "{}")
                ))
                .thenReturn(textTurn("MISSING not found, wallet checked."));

        AgentResponse resp = tradingAgentService.processUserMessage("alice", "Check MISSING and wallet", null);
        assertThat(resp.isSuccess()).isTrue();
        assertThat(resp.getToolsUsed()).containsExactly("get_stock_information", "get_wallet_balance");
        assertThat(resp.getStructuredData()).hasSize(1);
        assertThat(resp.getStructuredData().get(0).getKind()).isEqualTo(StructuredToolData.Kind.WALLET_BALANCE);
    }

    @Test
    void orderHistoryTruncatesAtMaxItemsAndCapsRepeatedCards() {
        for (int i = 0; i < 25; i++) {
            orderService.createBuyOrder("alice", new OrderRequest(UUID.randomUUID().toString(), "INFY", 1));
        }

        when(llmClient.chatCompletion(any()))
                .thenReturn(toolTurn(tc("c1", "get_order_history", "{\"page\":0,\"size\":50}")))
                .thenReturn(textTurn("Here are your orders."));

        AgentResponse resp = tradingAgentService.processUserMessage("alice", "All orders", null);
        assertThat(resp.getStructuredData()).hasSize(1);
        StructuredToolData data = resp.getStructuredData().get(0);
        assertThat(data.getTruncated()).isTrue();
        assertThat(data.getTotalCount()).isEqualTo(25);
        StructuredToolData.OrderHistorySnapshot snap = (StructuredToolData.OrderHistorySnapshot) data.getData();
        assertThat(snap.orders()).hasSize(StructuredToolData.MAX_ITEMS);

        // Card cap across multiple iterations (6 + 6 -> capped at MAX_STRUCTURED_CARDS = 8)
        reset(llmClient);
        when(llmClient.isEnabled()).thenReturn(true);
        when(llmClient.chatCompletion(any()))
                .thenReturn(toolTurn(
                        tc("a1", "get_wallet_balance", "{}"), tc("a2", "get_wallet_balance", "{}"),
                        tc("a3", "get_wallet_balance", "{}"), tc("a4", "get_wallet_balance", "{}"),
                        tc("a5", "get_wallet_balance", "{}"), tc("a6", "get_wallet_balance", "{}")
                ))
                .thenReturn(toolTurn(
                        tc("b1", "get_wallet_balance", "{}"), tc("b2", "get_wallet_balance", "{}"),
                        tc("b3", "get_wallet_balance", "{}"), tc("b4", "get_wallet_balance", "{}")
                ))
                .thenReturn(textTurn("Done."));

        AgentResponse capped = tradingAgentService.processUserMessage("alice", "Repeat wallet", null);
        assertThat(capped.getStructuredData()).hasSize(TradingAgentService.MAX_STRUCTURED_CARDS);
    }

    @Test
    void invalidAndUnknownStructuredDataInputsFailSafely() throws Exception {
        mockMvc.perform(post("/api/assistant/chat")
                        .with(user("alice"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.structuredData").doesNotExist());
    }

    @Test
    void structuredJsonCharacterBudgetEnforcedOnActualSerializedArray() throws Exception {
        // Test 1: Large LLM-facing payload (40,000 chars) + small structured card -> MUST be included!
        ToolRegistry customRegistry = new ToolRegistry(List.of(new AssistantTool() {
            @Override public String getName() { return "synthetic_tool"; }
            @Override public String getDescription() { return "Synthetic"; }
            @Override public ToolDefinition getToolDefinition() { return new ToolDefinition("synthetic_tool", "Synthetic", java.util.Map.of("type", "object")); }
            @Override public ToolResult execute(String username, String argumentsJson) {
                if (argumentsJson != null && argumentsJson.contains("oversized")) {
                    String huge = "X".repeat(TradingAgentService.MAX_STRUCTURED_JSON_CHARS + 100);
                    return ToolResult.success("{}", StructuredToolData.of(
                            "synthetic_tool", StructuredToolData.Kind.WALLET_BALANCE, Instant.now(),
                            new StructuredToolData.WalletSnapshot(new BigDecimal("100.00"), "INR", huge)));
                }
                if (argumentsJson != null && argumentsJson.contains("large_llm_small_card")) {
                    String hugeLlm = "{\"blob\":\"" + "L".repeat(40_000) + "\"}";
                    return ToolResult.success(hugeLlm, StructuredToolData.of(
                            "synthetic_tool", StructuredToolData.Kind.WALLET_BALANCE, Instant.now(),
                            new StructuredToolData.WalletSnapshot(new BigDecimal("1234.56"), "INR", "2026-12-11T10:00:00Z")));
                }
                // Medium ~11,000-char card so 2 fit (<=32,768) and 3rd overflows (>32,768)
                String pad = "P".repeat(10_800);
                return ToolResult.success("{}", StructuredToolData.of(
                        "synthetic_tool", StructuredToolData.Kind.WALLET_BALANCE, Instant.now(),
                        new StructuredToolData.WalletSnapshot(new BigDecimal("500.00"), "INR", pad)));
            }
        }));
        TradingAgentService isolatedAgent = new TradingAgentService(
                llmClient, customRegistry, conversationService, assistantProperties, objectMapper);

        // 1) Large LLM payload + small structured card -> accepted, not truncated
        when(llmClient.chatCompletion(any()))
                .thenReturn(toolTurn(tc("s1", "synthetic_tool", "{\"mode\":\"large_llm_small_card\"}")))
                .thenReturn(textTurn("Ok"));
        AgentResponse smallCardResp = isolatedAgent.processUserMessage("alice", "Small card", null);
        assertThat(smallCardResp.getStructuredData()).hasSize(1);
        assertThat(smallCardResp.getStructuredDataTruncated()).isNull();

        // 2) Single oversized card (>32768) -> excluded and marked truncated
        reset(llmClient);
        when(llmClient.isEnabled()).thenReturn(true);
        when(llmClient.chatCompletion(any()))
                .thenReturn(toolTurn(tc("s2", "synthetic_tool", "{\"mode\":\"oversized\"}")))
                .thenReturn(textTurn("Ok"));
        AgentResponse oversizedResp = isolatedAgent.processUserMessage("alice", "Oversized", null);
        assertThat(oversizedResp.getStructuredData()).isNull();
        assertThat(oversizedResp.getStructuredDataTruncated()).isTrue();

        // 3) Multiple cards across iterations: 2 cards just below 32768 fit; 3rd exceeds and is omitted
        reset(llmClient);
        when(llmClient.isEnabled()).thenReturn(true);
        when(llmClient.chatCompletion(any()))
                .thenReturn(toolTurn(
                        tc("m1", "synthetic_tool", "{\"mode\":\"med\"}"),
                        tc("m2", "synthetic_tool", "{\"mode\":\"med\"}")
                ))
                .thenReturn(toolTurn(tc("m3", "synthetic_tool", "{\"mode\":\"med\"}")))
                .thenReturn(textTurn("Ok"));
        AgentResponse multiResp = isolatedAgent.processUserMessage("alice", "Multi budget", null);
        assertThat(multiResp.getStructuredData()).hasSize(2);
        assertThat(multiResp.getStructuredDataTruncated()).isTrue();
        String serializedArray = objectMapper.writeValueAsString(multiResp.getStructuredData());
        assertThat(serializedArray.length()).isLessThanOrEqualTo(TradingAgentService.MAX_STRUCTURED_JSON_CHARS);
    }

    @Test
    void crossUserConversationIsolationPreserved() throws Exception {
        when(llmClient.chatCompletion(any()))
                .thenReturn(toolTurn(tc("c1", "get_wallet_balance", "{}")))
                .thenReturn(textTurn("Alice wallet."));

        AgentResponse aliceResp = tradingAgentService.processUserMessage("alice", "Wallet", null);
        mockMvc.perform(post("/api/assistant/chat")
                        .with(user("bob"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"" + aliceResp.getConversationId() + "\",\"message\":\"Steal\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.structuredData").doesNotExist());
    }
}
