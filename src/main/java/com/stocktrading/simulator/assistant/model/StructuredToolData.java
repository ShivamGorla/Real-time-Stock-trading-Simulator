package com.stocktrading.simulator.assistant.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Typed, allowlisted, lossless structured financial snapshot attached to {@link AgentResponse}
 * directly from successful server-side tool executions. Never populated from LLM prose.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class StructuredToolData {

    public static final int MAX_ITEMS = 20;

    public enum Kind {
        WALLET_BALANCE,
        PORTFOLIO_SUMMARY,
        HOLDINGS,
        ORDER_HISTORY,
        STOCK_INFORMATION,
        TRADE_PREVIEW
    }

    private String tool;
    private Kind kind;
    private Instant capturedAt;
    private Boolean truncated;
    private Integer totalCount;
    private Object data;

    public StructuredToolData() {}

    public StructuredToolData(String tool,
                              Kind kind,
                              Instant capturedAt,
                              Boolean truncated,
                              Integer totalCount,
                              Object data) {
        this.tool = tool;
        this.kind = kind;
        this.capturedAt = capturedAt != null ? capturedAt : Instant.now();
        this.truncated = truncated;
        this.totalCount = totalCount;
        this.data = data;
    }

    public static StructuredToolData of(String tool, Kind kind, Instant capturedAt, Object data) {
        return new StructuredToolData(tool, kind, capturedAt, null, null, data);
    }

    public static StructuredToolData bounded(String tool,
                                             Kind kind,
                                             Instant capturedAt,
                                             boolean truncated,
                                             int totalCount,
                                             Object data) {
        return new StructuredToolData(tool, kind, capturedAt, truncated, totalCount, data);
    }

    public String getTool() { return tool; }
    public Kind getKind() { return kind; }
    public Instant getCapturedAt() { return capturedAt; }
    public Boolean getTruncated() { return truncated; }
    public Integer getTotalCount() { return totalCount; }
    public Object getData() { return data; }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WalletSnapshot(
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal balance,
            String currency,
            String updatedAt
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PortfolioSnapshot(
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal walletBalance,
            String currency,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal totalInvestedValue,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal totalCurrentMarketValue,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal totalUnrealizedPnl,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal totalRealizedPnl,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal totalPnl,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal unrealizedReturnPercentage,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal totalAccountEquity,
            int openHoldingsCount,
            Instant generatedAt
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HoldingItem(
            String symbol,
            String companyName,
            Integer quantity,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal averageCost,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal currentPrice,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal investedValue,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal currentMarketValue,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal unrealizedPnl,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal unrealizedReturnPercentage,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal cumulativeRealizedPnl
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HoldingsSnapshot(List<HoldingItem> holdings) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OrderItem(
            Long id,
            String symbol,
            String companyName,
            String side,
            Integer quantity,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal quotedPrice,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal executionPrice,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal totalQuotedAmount,
            String status,
            String currency,
            Instant createdAt,
            Instant executedAt
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OrderHistorySnapshot(
            List<OrderItem> orders,
            int page,
            int size,
            long totalElements,
            int totalPages
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record StockSnapshot(
            String symbol,
            String companyName,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal currentPrice,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal previousPrice,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal change,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal changePercent,
            String currency,
            boolean simulated,
            Instant lastUpdated
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TradePreviewSnapshot(
            String symbol,
            String companyName,
            String side,
            Integer quantity,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal estimatedPrice,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal estimatedTotalAmount,
            String currency,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal currentWalletBalance,
            Integer currentHoldingQuantity,
            Boolean executable,
            @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal estimatedBalanceAfter,
            String validationMessage,
            String advisoryNotice,
            Instant generatedAt
    ) {}
}
