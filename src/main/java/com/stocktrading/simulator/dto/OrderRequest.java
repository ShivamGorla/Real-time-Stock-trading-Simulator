package com.stocktrading.simulator.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.io.IOException;
import java.math.BigInteger;

public class OrderRequest {

    @NotBlank(message = "Client order ID is required")
    @Pattern(regexp = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
             message = "Client order ID must be a valid UUID")
    @Size(max = 64, message = "Client order ID must not exceed 64 characters")
    private String clientOrderId;

    @NotBlank(message = "Stock symbol is required")
    @Size(min = 1, max = 20, message = "Stock symbol must be between 1 and 20 characters")
    private String symbol;

    /**
     * Strict whole-share order quantity.
     * Accepted input semantics: unquoted JSON integer token within 32-bit signed int range
     * and {@code >= 1} (and {@code <= stock.order.max-quantity} enforced by OrderService).
     * Fractional numbers (e.g. {@code 1.5}, {@code 1.0}), numeric strings ({@code "10"}),
     * booleans, {@code null}, and 32-bit integer overflows are rejected with HTTP 400.
     * Annotated for both Jackson 2 (active {@code preferred-json-mapper=jackson2}) and Jackson 3.
     */
    @NotNull(message = "Quantity is required")
    @Min(value = 1, message = "Quantity must be at least 1")
    @JsonDeserialize(using = StrictQuantityDeserializer.class)
    @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = StrictQuantityDeserializer2.class)
    private Integer quantity;

    public OrderRequest() {}

    public OrderRequest(String clientOrderId, String symbol, Integer quantity) {
        this.clientOrderId = clientOrderId;
        this.symbol = symbol;
        this.quantity = quantity;
    }

    public String getClientOrderId() { return clientOrderId; }
    public void setClientOrderId(String clientOrderId) { this.clientOrderId = clientOrderId; }
    public String getSymbol() { return symbol; }
    public void setSymbol(String symbol) { this.symbol = symbol; }
    public Integer getQuantity() { return quantity; }
    public void setQuantity(Integer quantity) { this.quantity = quantity; }

    public static class StrictQuantityDeserializer extends ValueDeserializer<Integer> {
        private static final BigInteger INT_MIN = BigInteger.valueOf(Integer.MIN_VALUE);
        private static final BigInteger INT_MAX = BigInteger.valueOf(Integer.MAX_VALUE);

        @Override
        public Integer deserialize(JsonParser p, DeserializationContext ctxt) throws JacksonException {
            JsonToken token = p.currentToken();
            if (token == JsonToken.VALUE_NULL) {
                return null;
            }
            if (token != JsonToken.VALUE_NUMBER_INT) {
                return (Integer) ctxt.handleUnexpectedToken(Integer.class, p);
            }
            BigInteger value = p.getBigIntegerValue();
            if (value.compareTo(INT_MIN) < 0 || value.compareTo(INT_MAX) > 0) {
                return ctxt.reportInputMismatch(Integer.class, "Quantity exceeds 32-bit integer range");
            }
            return value.intValueExact();
        }
    }

    public static class StrictQuantityDeserializer2 extends com.fasterxml.jackson.databind.JsonDeserializer<Integer> {
        private static final BigInteger INT_MIN = BigInteger.valueOf(Integer.MIN_VALUE);
        private static final BigInteger INT_MAX = BigInteger.valueOf(Integer.MAX_VALUE);

        @Override
        public Integer deserialize(com.fasterxml.jackson.core.JsonParser p,
                                   com.fasterxml.jackson.databind.DeserializationContext ctxt) throws IOException {
            com.fasterxml.jackson.core.JsonToken token = p.currentToken();
            if (token == com.fasterxml.jackson.core.JsonToken.VALUE_NULL) {
                return null;
            }
            if (token != com.fasterxml.jackson.core.JsonToken.VALUE_NUMBER_INT) {
                return (Integer) ctxt.handleUnexpectedToken(Integer.class, p);
            }
            BigInteger value = p.getBigIntegerValue();
            if (value.compareTo(INT_MIN) < 0 || value.compareTo(INT_MAX) > 0) {
                return ctxt.reportInputMismatch(Integer.class, "Quantity exceeds 32-bit integer range");
            }
            return value.intValueExact();
        }
    }
}
