# Multi-Party Expense Settlement Platform

## Problem
In groups (flatmates, trips, events), people pay unevenly and track debts messily. This app records shared expenses and works out a short list of payments that settles everyone.

## Run
Needs JDK 17 or newer. On Windows, double-click run.bat. On Mac or Linux, run `sh run.sh`. Or, from the `settlement-dashboard` folder:

    java Server.java

Open http://localhost:8080. Stop with Ctrl+C. Data is in memory, so it is lost on restart.

## Sample scenario
Add Asha, Ravi and Meena. Asha pays 900 and Ravi pays 300, each split among all three.

| Person | Balance |
|---|---|
| Asha | +Rs 500 |
| Ravi | -Rs 100 |
| Meena | -Rs 400 |

Settle plan: Meena pays Asha Rs 400, then Ravi pays Asha Rs 100.

## Architecture
    web/index.html  --fetch (form POST / JSON)-->  HttpServer  -->  Ledger (in-memory lists)

- `handle` routes requests and turns validation errors into HTTP 400.
- `Ledger` holds members and expenses. Its methods are `synchronized` because a thread pool serves requests.
- Balances and the plan are recalculated from the expenses each time, so they cannot drift out of sync.
- Money is `long` paise. Leftover paise go one each to the first participants (10000 / 3 = 3334, 3333, 3333).

## API
| Call | Form fields |
|---|---|
| GET /api/state | none |
| POST /api/members | name |
| POST /api/expenses | payer, amount (rupees), participants (comma-separated) |
| POST /api/reset | none |

Success returns the full state (amounts in paise). Validation errors return 400 with `{"error": "..."}`.

## Settlement algorithm
1. Balance = amount paid minus own shares. All balances sum to zero.
2. Put creditors in one max-heap and debtors (as positive amounts) in another.
3. Take the largest from each, pay the smaller amount, and re-insert any leftover.

Each payment clears at least one person and the last clears two, so there are at most N-1 payments. Heap operations make settlement O(N log N). Computing balances first is proportional to the total number of shares.

**Honest note:** greedy is not always the true minimum. Finding the minimum is NP-hard. Example: balances A +6, B +4, C -4, D -3, E -3. Greedy makes 4 payments, but 3 are enough (C pays B 4, D pays A 3, E pays A 3).

## Limitations
No login, no editing or deleting single expenses, equal splits only, data not saved.

## Future upgrades
- MySQL with JDBC
- Spring Boot
- JWT login
- React
- Deployment

## Quick start
Windows: extract the zip, then double-click `run.bat`. Mac/Linux: run `sh run.sh`. JDK 17+ is required.
