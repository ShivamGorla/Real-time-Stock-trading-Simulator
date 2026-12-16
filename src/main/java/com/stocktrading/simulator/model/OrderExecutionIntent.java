package com.stocktrading.simulator.model;

/**
 * Persisted execution intent recorded atomically when an order is created.
 * Distinguishes intentional manual orders, auto-recoverable immediate market orders,
 * and pre-migration historical rows.
 */
public enum OrderExecutionIntent {
    MANUAL,
    AUTO_RECOVERABLE,
    LEGACY_UNKNOWN
}
