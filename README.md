# Tomato Live

Backend for food delivery: orders, payments, rider dispatch and live tracking.

Java 21, Spring Boot 3.5, MySQL 8. API docs are at `/docs`.

## How it works

```
HTTP API ──► orders, payments ──► MySQL ◄── dispatch workers (background threads)
                                    ▲              │ offer to nearest rider
rider pings ──► in-memory grid ─────┘ (batched)    ▼
                     └──────────► tracking hub ──► SSE stream to the customer
```

It is one deployable with separate modules:

| Package | Job |
|---|---|
| `auth` | JWT login, roles, rate limits |
| `order` | Order state machine, idempotent creation |
| `payment` | Signed webhook |
| `rider` | Location pings, nearest-rider search |
| `dispatch` | Queue worker, offers, accepting |
| `tracking` | SSE stream, ETA, delay reasons |
| `support` | AI support |
| `eval` | Test hook, only with `EVAL_ENABLED=true` |

## Run it

You need Java 21, Maven and MySQL 8.0.16 or newer. The database and tables are created on first start.

```
DB_PASSWORD=your_password EVAL_ENABLED=true mvn spring-boot:run
```

| Variable | Default | Meaning |
|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local MySQL, `root`, none | Database |
| `PORT` | 8080 | HTTP port |
| `JWT_SECRET` | random at each start | At least 32 characters. Set it when deployed |
| `WEBHOOK_SECRET` | the public test secret | Payment signature secret |
| `EVAL_ENABLED` | false | Turns on `POST /api/eval/actors` |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | none | Creates the first admin |
| `OFFER_SECONDS`, `DISPATCH_RADIUS_KM`, `DISPATCH_WORKERS` | 30, 5, 4 | Dispatch settings |
| `LLM_URL`, `LLM_API_KEY`, `LLM_MODEL` | none | Any OpenAI-compatible chat API with tools |

## Tests

- `mvn test`: state machine, ETA and delay reasons, and dispatch races against MySQL (needs `DB_PASSWORD`).
- `LiveCheck` (run its `main` while the app runs): over 50 checks of the real API.
- `Simulator` (same way): 100 moving riders and 300 orders in 2 minutes. Arguments: `riders orders seconds`,
  for example `100 200 60`. Set `BASE_URL` to test a deployed app.

## API

Send `Authorization: Bearer <token>`. Errors always look like
`{"error": {"code": "...", "message": "...", "details": []}}`.

| Endpoint | Who |
|---|---|
| `POST /api/auth/register`, `POST /api/auth/login` | everyone |
| `POST /api/orders` with `Idempotency-Key` | customer |
| `GET /api/orders/:id` | the order's customer, restaurant and rider, admin |
| `POST /api/orders/:id/status` with `{"status"}` | see below |
| `GET /api/orders/:id/track` (SSE) | same as reading the order |
| `POST /api/payments/webhook` | payment provider, by signature |
| `POST /api/riders/:id/location` with `{"lat","lng"}` | that rider |
| `GET /api/riders/:id/offers`, `POST /api/riders/:id/offers/:offerId/accept` | that rider |
| `GET /api/riders/:id` | that rider, admin |
| `POST /api/support/ask` with `{"question", "order_id"}` (`order_id` optional) | logged-in users |
| `GET /api/ops/delays` | admin |

Example order body:

```json
{"restaurant_id": "...", "items": [{"name": "Thali", "qty": 1, "price": 120}], "drop": {"lat": 18.53, "lng": 73.86}}
```

Without `drop`, the customer's saved location is used.

### Order status

`PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`. The restaurant sets ACCEPTED (only after payment) and
READY; the assigned rider sets PICKED_UP and DELIVERED. Cancelling: the customer while PLACED, the restaurant until
READY, an admin until pick-up. Anything else gives 409 or 403.

### Live tracking

Each SSE message is JSON with `status`, `rider` (`lat`, `lng`, `online`), `eta_seconds`, `late` and `delay_reason`.
The first message is the current state. After that one arrives on every change, on every rider ping, and at least
every 10 seconds. The stream ends when the order is delivered or cancelled. Browsers cannot set headers on
`EventSource`, so this endpoint also accepts `?token=`.

## Design decisions

**No double assignment.** Every change locks the order row first and the rider row second, always in that order. While
holding both, `accept` checks the offer, the order and the rider's capacity again. MySQL also refuses a second live
offer for an order (unique index `one_live_offer`) and an `active_count` above capacity (CHECK), so even a bug in the
code cannot break the rule.

**Accepting after the timeout.** The expiry time is compared with the database clock at the moment of accepting, after
taking the locks. A late accept gets 409 `OFFER_EXPIRED`, even if the worker has not moved the order on yet.

**The queue.** `dispatch_jobs` is a MySQL table. The job is written in the same transaction that makes the order READY,
so an order cannot be READY without a job. Workers take jobs with `FOR UPDATE SKIP LOCKED`, so they never take the
same one, and a job survives a crash. An order that finds no rider in 15 minutes leaves the queue and shows up in
`/api/ops/delays` as `NO_RIDER_AVAILABLE`.

**Location writes.** A ping changes only memory: a grid of about 1 km cells. Every 2 seconds the riders that moved are
saved to MySQL in one batch. A nearest-rider search reads only the cells near the restaurant. Riders silent for 60
seconds are offline and get no offers.

**Payments.** The HMAC is checked on the raw body in constant time, and signatures older than 5 minutes are rejected.
The event id is a primary key, so a repeated event changes nothing. The amount must match the order total.

**AI support.** The model only chooses a tool. The tool reads the order from the database, and the answer is built from
that result, so the model cannot invent a status. If no model is configured or it fails, keyword rules choose the tool.

## Known limits

- Rider positions, tracking streams and rate limits live in memory, so run one instance. To scale out, move positions to
  Redis GEO and send tracking updates through Redis pub/sub; dispatch already works with several instances.
- There is no menu: item prices come from the request. A real shop would look them up.
- ETA uses straight-line distance, a road factor and an average speed, not live traffic.
