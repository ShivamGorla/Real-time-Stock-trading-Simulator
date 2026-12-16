package com.stocktrading.simulator.exception;

import com.stocktrading.simulator.model.OrderStatus;

/**
 * Thrown when an immediate market order fails deterministic business validation
 * (such as insufficient wallet funds or insufficient share holdings) and is
 * persisted in terminal {@link OrderStatus#REJECTED} state.
 */
public class OrderRejectedException extends RuntimeException {

    private final Long orderId;
    private final String clientOrderId;
    private final OrderStatus status;

    public OrderRejectedException(String message, Long orderId, String clientOrderId) {
        super(message);
        this.orderId = orderId;
        this.clientOrderId = clientOrderId;
        this.status = OrderStatus.REJECTED;
    }

    public Long getOrderId() { return orderId; }
    public String getClientOrderId() { return clientOrderId; }
    public OrderStatus getStatus() { return status; }
}
