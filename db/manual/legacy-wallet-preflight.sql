-- READ-ONLY legacy-wallet preflight for a BACKED-UP COPY of the target MySQL database.
-- Never run against an unverified database. Does not create wallets or modify balances.
-- Execute in the target schema, after verifying SELECT DATABASE() names the intended schema.
SELECT DATABASE() AS selected_schema;
SELECT u.id, u.username, u.created_at
FROM users u LEFT JOIN wallets w ON w.user_id = u.id
WHERE w.id IS NULL
ORDER BY u.id;

-- Legacy users without a wallet who nevertheless have trading/payment activity require
-- manual reconciliation. DO NOT automatically give them the initial INR 100,000 again.
SELECT u.id, u.username,
       (SELECT COUNT(*) FROM orders o WHERE o.user_id = u.id) AS orders_count,
       (SELECT COUNT(*) FROM trades t WHERE t.user_id = u.id) AS trades_count,
       (SELECT COUNT(*) FROM payment_transactions p WHERE p.user_id = u.id) AS payments_count,
       (SELECT COUNT(*) FROM holdings h WHERE h.user_id = u.id) AS holdings_count
FROM users u LEFT JOIN wallets w ON w.user_id = u.id
WHERE w.id IS NULL
ORDER BY u.id;

-- Investigate missing initial-balance ledger entries; do not invent missing history.
SELECT w.id AS wallet_id, w.user_id, w.balance
FROM wallets w
WHERE NOT EXISTS (
    SELECT 1 FROM wallet_transactions wt
    WHERE wt.wallet_id = w.id AND wt.category = 'INITIAL_BALANCE'
)
ORDER BY w.user_id;

-- Account-level ledger duplicates should be zero, before and after migration.
SELECT wallet_id, reference_id, COUNT(*) AS duplicates
FROM wallet_transactions
GROUP BY wallet_id, reference_id
HAVING COUNT(*) > 1;
