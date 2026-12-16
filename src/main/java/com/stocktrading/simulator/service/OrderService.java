package com.stocktrading.simulator.service;

import com.stocktrading.simulator.dto.OrderRequest;
import com.stocktrading.simulator.dto.OrderResponse;
import com.stocktrading.simulator.exception.DuplicateOrderException;
import com.stocktrading.simulator.exception.InsufficientBalanceException;
import com.stocktrading.simulator.exception.InsufficientFundsException;
import com.stocktrading.simulator.exception.InsufficientHoldingException;
import com.stocktrading.simulator.exception.InsufficientSharesException;
import com.stocktrading.simulator.exception.OrderRejectedException;
import com.stocktrading.simulator.exception.ResourceNotFoundException;
import com.stocktrading.simulator.exception.WalletBalanceLimitExceededException;
import com.stocktrading.simulator.model.*;
import com.stocktrading.simulator.repository.OrderRepository;
import com.stocktrading.simulator.repository.StockRepository;
import com.stocktrading.simulator.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class OrderService {

    private static final BigDecimal MAX_TOTAL_AMOUNT = new BigDecimal("99999999999999.99");

    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final StockRepository stockRepository;
    private final OrderExecutionService orderExecutionService;
    private final TransactionTemplate transactionTemplate;

    @Value("${stock.order.max-quantity:100000}")
    private int maxQuantity = 100000;

    @Value("${stock.order.auto-execute:false}")
    private boolean autoExecute;

    public OrderService(OrderRepository orderRepository,
                        UserRepository userRepository,
                        StockRepository stockRepository,
                        OrderExecutionService orderExecutionService,
                        PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.userRepository = userRepository;
        this.stockRepository = stockRepository;
        this.orderExecutionService = orderExecutionService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public OrderResponse createBuyOrder(String username, OrderRequest request) {
        return createOrder(username, request, OrderSide.BUY);
    }

    public OrderResponse createSellOrder(String username, OrderRequest request) {
        return createOrder(username, request, OrderSide.SELL);
    }

    public OrderResponse createOrder(String username, OrderRequest request, OrderSide side) {
        if (username == null || username.trim().isEmpty()) {
            throw new IllegalArgumentException("Username is required");
        }
        if (request == null) {
            throw new IllegalArgumentException("Order request cannot be null");
        }

        // Phase 1: Validate, create, and commit PENDING order in its own transaction
        Order savedOrder;
        String trimmedUsername = username.trim();
        String clientOrderId = request.getClientOrderId() != null ? request.getClientOrderId().trim() : "";
        String symbol = request.getSymbol() != null ? request.getSymbol().trim() : "";
        Integer quantity = request.getQuantity();
        try {
            savedOrder = transactionTemplate.execute(status -> {
                User user = userRepository.findByUsername(trimmedUsername)
                        .orElseThrow(() -> new ResourceNotFoundException("User not found: " + username));

                if (clientOrderId.isEmpty()) {
                    throw new IllegalArgumentException("Client order ID is required");
                }
                try {
                    UUID.fromString(clientOrderId);
                } catch (IllegalArgumentException ex) {
                    throw new IllegalArgumentException("Client order ID must be a valid UUID: " + clientOrderId);
                }

                if (symbol.isEmpty()) {
                    throw new IllegalArgumentException("Stock symbol is required");
                }

                if (quantity == null || quantity <= 0) {
                    throw new IllegalArgumentException("Quantity must be greater than zero");
                }
                if (quantity > maxQuantity) {
                    throw new IllegalArgumentException("Quantity exceeds maximum allowed limit of " + maxQuantity + " shares");
                }

                // Idempotency check: look up existing order for this user & clientOrderId
                Order existing = orderRepository.findByUserAndClientOrderId(user, clientOrderId).orElse(null);
                if (existing != null) {
                    validateReplayParameters(existing, side, symbol, quantity, clientOrderId);
                    return existing;
                }

                Stock stock = stockRepository.findBySymbolIgnoreCase(symbol)
                        .orElseThrow(() -> new ResourceNotFoundException("Stock with symbol '" + symbol.toUpperCase() + "' not found"));

                // Capture server-determined quoted price snapshot (never trust client)
                BigDecimal quotedPrice = stock.getCurrentPrice().setScale(2, RoundingMode.HALF_UP);
                BigDecimal totalQuotedAmount = quotedPrice.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);

                if (totalQuotedAmount.compareTo(MAX_TOTAL_AMOUNT) > 0) {
                    throw new IllegalArgumentException("Total order amount exceeds allowed monetary system limits");
                }

                OrderExecutionIntent intent = autoExecute
                        ? OrderExecutionIntent.AUTO_RECOVERABLE
                        : OrderExecutionIntent.MANUAL;

                Order order = new Order(
                        clientOrderId,
                        user,
                        stock,
                        side,
                        quantity,
                        quotedPrice,
                        totalQuotedAmount,
                        Instant.now(),
                        intent
                );

                return orderRepository.saveAndFlush(order);
            });
        } catch (DataIntegrityViolationException ex) {
            if (isDuplicateClientOrderException(ex)) {
                Order winner = transactionTemplate.execute(status -> {
                    Order found = userRepository.findByUsername(trimmedUsername)
                            .flatMap(u -> orderRepository.findByUserAndClientOrderId(u, clientOrderId))
                            .orElse(null);
                    if (found != null) {
                        validateReplayParameters(found, side, symbol, quantity, clientOrderId);
                        found.getUser().getUsername();
                        found.getStock().getCompanyName();
                    }
                    return found;
                });
                if (winner != null) {
                    savedOrder = winner;
                } else {
                    throw new DuplicateOrderException("An order with clientOrderId '" + clientOrderId + "' was concurrently submitted");
                }
            } else {
                throw ex;
            }
        }

        // Phase 2: Inspect persisted status and settle if eligible.
        if (savedOrder.getStatus() == OrderStatus.EXECUTED) {
            return new OrderResponse(savedOrder);
        }
        if (savedOrder.getStatus() == OrderStatus.REJECTED) {
            throw new OrderRejectedException(
                    "Order was previously rejected; submit a new order to try again",
                    savedOrder.getId(),
                    savedOrder.getClientOrderId()
            );
        }
        if (savedOrder.getStatus() == OrderStatus.CANCELLED) {
            throw new IllegalStateException("Order with id " + savedOrder.getId() + " is CANCELLED");
        }

        if (savedOrder.getExecutionIntent() == OrderExecutionIntent.MANUAL) {
            return new OrderResponse(savedOrder);
        }
        if (savedOrder.getExecutionIntent() == OrderExecutionIntent.LEGACY_UNKNOWN) {
            throw new IllegalStateException(
                    "Historical pending order requires manual review; automatic recovery is disabled"
            );
        }

        if (autoExecute && orderExecutionService.isSettlementAvailable()) {
            try {
                return orderExecutionService.executeOrder(savedOrder.getId(), username);
            } catch (InsufficientFundsException | InsufficientBalanceException
                     | InsufficientSharesException | WalletBalanceLimitExceededException ex) {
                return handleDeterministicRejection(savedOrder.getId(), savedOrder.getClientOrderId(), ex.getMessage());
            } catch (IllegalStateException ex) {
                Order current = orderRepository.findByIdWithDetails(savedOrder.getId()).orElse(null);
                if (current != null && current.getStatus() == OrderStatus.EXECUTED) {
                    return new OrderResponse(current);
                }
                if (current != null && current.getStatus() == OrderStatus.REJECTED) {
                    throw new OrderRejectedException(
                            "Order was previously rejected; submit a new order to try again",
                            current.getId(),
                            current.getClientOrderId()
                    );
                }
                throw ex;
            }
        }

        return new OrderResponse(savedOrder);
    }

    private void validateReplayParameters(Order existing, OrderSide side, String symbol, Integer quantity, String clientOrderId) {
        if (existing.getSide() != side
                || !existing.getStock().getSymbol().equalsIgnoreCase(symbol)
                || !existing.getQuantity().equals(quantity)) {
            throw new DuplicateOrderException(
                    "An order with clientOrderId '" + clientOrderId + "' already exists with different parameters"
            );
        }
    }

    private OrderResponse handleDeterministicRejection(Long orderId, String clientOrderId, String reason) {
        Order outcome = transactionTemplate.execute(status -> {
            int updated = orderRepository.updateStatusIfCurrent(orderId, OrderStatus.PENDING, OrderStatus.REJECTED);
            if (updated == 0) {
                return orderRepository.findByIdWithDetails(orderId).orElse(null);
            }
            return null;
        });
        if (outcome != null && outcome.getStatus() == OrderStatus.EXECUTED) {
            return new OrderResponse(outcome);
        }
        throw new OrderRejectedException(reason, orderId, clientOrderId);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> getUserOrders(String username) {
        User user = userRepository.findByUsername(username.trim())
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + username));

        return orderRepository.findByUserOrderByCreatedAtDescIdDesc(user).stream()
                .map(OrderResponse::new)
                .collect(Collectors.toList());
    }

    /**
     * Database-level filtered and paginated order history query with overflow-safe offset handling.
     */
    @Transactional(readOnly = true)
    public Page<OrderResponse> getUserOrdersPage(String username,
                                                 OrderSide side,
                                                 String symbol,
                                                 int page,
                                                 int size) {
        if (page < 0) {
            throw new IllegalArgumentException("Page index must be zero or positive");
        }
        if (size <= 0) {
            throw new IllegalArgumentException("Page size must be greater than zero");
        }
        User user = userRepository.findByUsername(username.trim())
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + username));

        String normalizedSymbol = (symbol != null && !symbol.isBlank())
                ? symbol.trim().toUpperCase()
                : null;

        // Guard against 32-bit int overflow in page * size and Hibernate firstResult(int) limits
        long offset = (long) page * (long) size;
        if (offset > Integer.MAX_VALUE) {
            long totalElements = orderRepository.countUserOrdersFiltered(user, side, normalizedSymbol);
            return new PageImpl<>(List.of(), PageRequest.of(0, size), totalElements);
        }

        return orderRepository.findUserOrdersFiltered(user, side, normalizedSymbol, PageRequest.of(page, size))
                .map(OrderResponse::new);
    }

    @Transactional(readOnly = true)
    public OrderResponse getUserOrderById(String username, Long orderId) {
        User user = userRepository.findByUsername(username.trim())
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + username));

        Order order = orderRepository.findByIdAndUser(orderId, user)
                .orElseThrow(() -> new ResourceNotFoundException("Order with id " + orderId + " not found"));

        return new OrderResponse(order);
    }

    public int getMaxQuantity() {
        return maxQuantity;
    }

    public boolean isAutoExecute() {
        return autoExecute;
    }

    private boolean isDuplicateClientOrderException(DataIntegrityViolationException ex) {
        if (ex == null) {
            return false;
        }

        Throwable current = ex;
        while (current != null) {
            if (current instanceof org.hibernate.exception.ConstraintViolationException cve) {
                String constraintName = cve.getConstraintName();
                if (constraintName != null && constraintName.toLowerCase().contains("uk_user_client_order_id")) {
                    return true;
                }
            }

            String message = current.getMessage();
            if (message != null && message.toLowerCase().contains("uk_user_client_order_id")) {
                return true;
            }

            current = current.getCause();
        }

        return false;
    }
}
