'use strict';

/**
 * Batch B Stage 3-5: Fail-closed historical trade reconstruction for holdings.remaining_cost_basis.
 *
 * Uses exact BigInt paise integer arithmetic (no floating-point) and deterministic ordering
 * (executed_at ASC, id ASC). Refuses to run against permanent stock_trading_simulator unless
 * ALLOW_PERMANENT_DB_MIGRATION=true is explicitly set, and refuses to overwrite post-migration
 * updates once remaining_cost_basis is NOT NULL.
 */

const { execFileSync } = require('node:child_process');

const dbName = process.env.MIGRATION_DB || 'stocksim_smoke_test';
if (dbName === 'stock_trading_simulator' && process.env.ALLOW_PERMANENT_DB_MIGRATION !== 'true') {
  console.error('ABORT: Refusing to modify permanent database stock_trading_simulator without explicit approval.');
  process.exit(2);
}

const dbUser = process.env.DB_USERNAME;
const dbPass = process.env.DB_PASSWORD;
if (!dbUser || !dbPass) {
  console.error('ABORT: DB_USERNAME and DB_PASSWORD environment variables are required.');
  process.exit(2);
}

const dbHost = process.env.MIGRATION_HOST;
const dbPort = process.env.MIGRATION_PORT;

function runSql(sql) {
  const args = [];
  if (dbHost || dbPort) {
    args.push('--no-defaults', '--protocol=tcp');
    if (dbHost) args.push('-h', dbHost);
    if (dbPort) args.push('-P', dbPort);
  }
  args.push('-u', dbUser, '-N', '-B', '-D', dbName, '-e', sql);
  return execFileSync(
    'mysql',
    args,
    {
      env: { ...process.env, MYSQL_PWD: dbPass },
      encoding: 'utf8',
    }
  ).trim();
}

function parsePaise(decimalStr) {
  const s = String(decimalStr).trim();
  if (!/^-?\d+(\.\d{1,2})?$/.test(s)) {
    throw new Error(`Invalid monetary string for paise conversion: ${s}`);
  }
  const neg = s.startsWith('-');
  const clean = neg ? s.slice(1) : s;
  const [whole, frac = ''] = clean.split('.');
  const paise = BigInt(whole) * 100n + BigInt(frac.padEnd(2, '0'));
  return neg ? -paise : paise;
}

function formatPaise(paise) {
  const neg = paise < 0n;
  const abs = neg ? -paise : paise;
  const whole = abs / 100n;
  const frac = (abs % 100n).toString().padStart(2, '0');
  return `${neg ? '-' : ''}${whole}.${frac}`;
}

function divHalfUp(num, den) {
  if (den <= 0n || num < 0n) {
    throw new Error(`Invalid HALF_UP inputs: ${num} / ${den}`);
  }
  return (num * 2n + den) / (2n * den);
}

// Guard: verify column exists and is still nullable (prevents overwriting post-migration cost-basis updates)
const colMeta = runSql(
  `SELECT IS_NULLABLE FROM information_schema.columns ` +
    `WHERE table_schema = '${dbName}' AND table_name = 'holdings' AND column_name = 'remaining_cost_basis';`
);
if (!colMeta) {
  console.error('ABORT: holdings.remaining_cost_basis column does not exist. Run Stage 2 first.');
  process.exit(1);
}
if (colMeta === 'NO') {
  console.error('ABORT: holdings.remaining_cost_basis is already NOT NULL (migration finalized). Refusing to overwrite post-migration cost-basis updates.');
  process.exit(1);
}

// Guard: detect orphan trades (trades with no matching holding row)
const orphanTradeCount = Number(runSql(
  `SELECT COUNT(*) FROM trades t LEFT JOIN holdings h ON t.user_id = h.user_id AND t.stock_id = h.stock_id WHERE h.id IS NULL;`
));
if (orphanTradeCount > 0) {
  console.error(`PREFLIGHT FAILED: Detected ${orphanTradeCount} orphan trade record(s) without a matching holding row.`);
  process.exit(1);
}

// Stage 3: Preflight & deterministic reconstruction
const holdingsRaw = runSql(
  'SELECT id, user_id, stock_id, quantity, average_cost, total_realized_pnl, remaining_cost_basis FROM holdings ORDER BY id ASC;'
);
const holdings = holdingsRaw
  ? holdingsRaw.split(/\r?\n/).map((line) => {
      const [id, userId, stockId, quantity, averageCost, totalRealizedPnl, remainingCostBasis] = line.split('\t');
      return {
        id: Number(id),
        userId: Number(userId),
        stockId: Number(stockId),
        quantity: Number(quantity),
        averageCost,
        totalRealizedPnl,
        remainingCostBasis,
      };
    })
  : [];

const updates = [];
const discrepancies = [];

for (const h of holdings) {
  const tradesRaw = runSql(
    `SELECT id, side, quantity, total_amount, executed_at FROM trades ` +
      `WHERE user_id = ${h.userId} AND stock_id = ${h.stockId} ORDER BY executed_at ASC, id ASC;`
  );
  const trades = tradesRaw
    ? tradesRaw.split(/\r?\n/).map((line) => {
        const [id, side, quantity, totalAmount, executedAt] = line.split('\t');
        return {
          id: Number(id),
          side,
          quantity: BigInt(quantity),
          totalAmountPaise: parsePaise(totalAmount),
          executedAt,
        };
      })
    : [];

  if (h.quantity > 0 && trades.length === 0) {
    discrepancies.push(`Holding id=${h.id} (user=${h.userId}, stock=${h.stockId}) has qty=${h.quantity} but 0 trades`);
    continue;
  }

  let qty = 0n;
  let remainingPaise = 0n;
  let reconstructedPnlPaise = 0n;

  for (const t of trades) {
    if (t.quantity <= 0n || t.totalAmountPaise <= 0n) {
      discrepancies.push(`Holding id=${h.id}: invalid trade id=${t.id} (qty=${t.quantity}, total=${t.totalAmountPaise})`);
      qty = -1n;
      break;
    }
    if (t.side === 'BUY') {
      qty += t.quantity;
      remainingPaise += t.totalAmountPaise;
    } else if (t.side === 'SELL') {
      if (qty < t.quantity) {
        discrepancies.push(`Holding id=${h.id}: oversell at trade id=${t.id} (held=${qty}, sell=${t.quantity})`);
        qty = -1n;
        break;
      }
      let allocatedPaise;
      if (qty === t.quantity) {
        allocatedPaise = remainingPaise;
        remainingPaise = 0n;
        qty = 0n;
      } else {
        allocatedPaise = divHalfUp(remainingPaise * t.quantity, qty);
        remainingPaise -= allocatedPaise;
        qty -= t.quantity;
      }
      reconstructedPnlPaise += t.totalAmountPaise - allocatedPaise;
    } else {
      discrepancies.push(`Holding id=${h.id}: unknown trade side ${t.side} at trade id=${t.id}`);
      qty = -1n;
      break;
    }
  }

  if (qty < 0n) {
    continue;
  }
  if (qty !== BigInt(h.quantity)) {
    discrepancies.push(
      `Holding id=${h.id} quantity mismatch: reconstructed=${qty}, persisted=${h.quantity}`
    );
    continue;
  }

  const expectedCostBasis = formatPaise(remainingPaise);
  const alreadyPopulated = h.remainingCostBasis !== 'NULL';
  if (alreadyPopulated) {
    const actualPaise = parsePaise(h.remainingCostBasis);
    if (actualPaise !== remainingPaise) {
      discrepancies.push(
        `Holding id=${h.id} (user=${h.userId}, stock=${h.stockId}) pre-populated remaining_cost_basis mismatch: expected=${expectedCostBasis}, actual=${formatPaise(actualPaise)}`
      );
      continue;
    }
  }

  const persistedPnlPaise = parsePaise(h.totalRealizedPnl);
  const pnlDiffPaise = reconstructedPnlPaise - persistedPnlPaise;
  updates.push({
    id: h.id,
    quantity: h.quantity,
    alreadyPopulated,
    remainingCostBasis: expectedCostBasis,
    reconstructedPnl: formatPaise(reconstructedPnlPaise),
    persistedPnl: h.totalRealizedPnl,
    historicalPnlDiff: formatPaise(pnlDiffPaise),
  });
}

if (discrepancies.length > 0) {
  console.error('PREFLIGHT FAILED (failing closed; no rows updated):');
  for (const d of discrepancies) console.error(' - ' + d);
  process.exit(1);
}

// Stage 4: Populate only NULL rows in one atomic InnoDB transaction (safe resume after interruption)
const toUpdate = updates.filter((u) => !u.alreadyPopulated);
if (toUpdate.length > 0) {
  const sqlStatements = ['START TRANSACTION;'];
  for (const u of toUpdate) {
    sqlStatements.push(
      `UPDATE holdings SET remaining_cost_basis = ${u.remainingCostBasis} WHERE id = ${u.id} AND remaining_cost_basis IS NULL;`
    );
  }
  sqlStatements.push('COMMIT;');
  runSql(sqlStatements.join('\n'));
}

// Stage 5: Post-population reconciliation
const nullCount = Number(runSql('SELECT COUNT(*) FROM holdings WHERE remaining_cost_basis IS NULL;'));
const closedNonZero = Number(runSql('SELECT COUNT(*) FROM holdings WHERE quantity = 0 AND remaining_cost_basis <> 0.00;'));
const negativeCount = Number(runSql('SELECT COUNT(*) FROM holdings WHERE remaining_cost_basis < 0.00;'));

const historicalPnlDifferences = updates.filter((u) => u.historicalPnlDiff !== '0.00');
console.log(JSON.stringify({
  database: dbName,
  holdingsInspected: holdings.length,
  holdingsPopulatedThisRun: toUpdate.length,
  nullCount,
  closedNonZero,
  negativeCount,
  historicalPnlDifferencesCount: historicalPnlDifferences.length,
  historicalPnlDifferencesSample: historicalPnlDifferences.slice(0, 10),
}, null, 2));

if (nullCount !== 0 || closedNonZero !== 0 || negativeCount !== 0) {
  console.error('POST-POPULATION RECONCILIATION FAILED');
  process.exit(1);
}
