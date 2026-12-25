# Tomato Live

Backend for food delivery: orders, payments, rider dispatch and live tracking.

Java 21, Spring Boot 3.5, MySQL 8.

- **Live:** https://tomato-live-production-b226f708.up.railway.app
- **API docs:** https://tomato-live-production-b226f708.up.railway.app/docs
- **Design, data model and trade-offs:** [ARCHITECTURE.md](ARCHITECTURE.md)

## Feature status

| Feature | Status |
|---|---|
| M1 Auth and roles, validation, one error format | Done |
| M2 Order state machine, idempotent creation | Done |
| M3 Rider locations, offline after 60 seconds | Done, in memory with batched saves to MySQL |
| M4 Dispatch with 30-second offers | Done |
| M5 Live tracking (SSE) with ETA | Done. The ETA does not use live traffic |
| M6 Signed, idempotent payment webhook | Done |
| M7 AI support and delay reasons | Done |
| G1 Dispatch race tests | Done (`DispatchRaceTest`) |
| G2 Simulator | Done (`Simulator`) |
| Bonus: rate limiting | Done on orders, pings and support |
| Bonus: batching two orders on one route, surge-aware assignment | Not built |
| Frontend | Not built (optional) |

## Test logins

These accounts are on the live app. The password for all three is `demo-tomato-2026`.

| Role | Email |
|---|---|
| Customer | `customer@tomato.demo` |
| Restaurant | `restaurant@tomato.demo` |
| Rider | `rider@tomato.demo` |

Call `POST /api/auth/login`, copy the `token`, and use it under **Authorize** on `/docs`. `POST /api/eval/actors` also
creates any number of test users with tokens. The admin account is set with environment variables and is not published.

## Run it

You need Java 21, Maven and MySQL 8.0.16 or newer. The database and tables are created on first start. All settings are
listed in [.env.example](.env.example). The app reads them as environment variables; it does not load a `.env` file.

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




### Simulation result

100 moving riders and 300 orders in 2 minutes, on my laptop:

| Check | Result |
|---|---|
| Orders delivered | 300 of 300 |
| Orders with two riders | 0 |
| Riders over capacity | 0 |
| Ready to accepted, middle value | 365 ms |
| Ready to accepted, slowest | 709 ms |

The same simulation also passed on the live app.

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


## AI usage log

- **My part:** I set up the project, chose the database and hosting, integrated and ran every step, fixed setup problems, tested it with 100 riders and 300 orders, and deployed it on Railway.
- **AI assistant:** used for writing code, tests and documentation, one step at a time.
- **In the product:** the support API uses a language model to understand the question. The answer always comes from the database.