package com.stocktrading.simulator.exception;

/**
 * Thrown when a wallet top-up would cause the wallet balance to exceed the supported
 * maximum {@code DECIMAL(15,2)} limit. Extends {@link IllegalStateException} for
 * backward-compatible adapter contracts while allowing {@code PaymentService} to
 * transition deterministic cap rejections to terminal {@code FAILED} state.
 */
public class WalletBalanceLimitExceededException extends IllegalStateException {

    public WalletBalanceLimitExceededException(String message) {
        super(message);
    }
}
