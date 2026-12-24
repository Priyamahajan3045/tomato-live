# Architecture

One Spring Boot app with clear modules, one MySQL database and an optional language model.

## Diagram

```mermaid
flowchart LR
  C[Customer app] -->|orders| API
  R[Restaurant app] -->|accept, ready| API
  P[Payment provider] -->|signed webhook| API
  D[Rider app] -->|pings every 5 s| LOC
  D -->|get and accept offers| API

  subgraph app[Tomato Live]
    API[HTTP API]
    LOC[Location grid in memory]
    W[Dispatch workers]
    T[Tracking hub]
    S[AI support]
  end

  API -->|READY adds a job| DB[(MySQL)]
  W -->|take jobs, save offers| DB
  W -->|nearest riders| LOC
  LOC -->|one batch every 2 s| DB
  LOC -->|rider moved| T
  API -->|order changed| T
  T -->|SSE: status, location, ETA| C
  API --> S
  S -->|reads the order| DB
  S -->|which tool?| LLM[Language model]
```

| Package | Job |
|---|---|
| `auth` | JWT login, roles, rate limits |
| `order` | State machine, idempotent creation |
| `payment` | Signed webhook |
| `rider` | Location pings, nearest-rider search |
| `dispatch` | Queue workers, offers, accepting |
| `tracking` | SSE streams, ETA, delay reasons |
| `support` | AI support |
| `eval` | Test hook, only with `EVAL_ENABLED=true` |

## Order states

```mermaid
stateDiagram-v2
  [*] --> PLACED
  PLACED --> ACCEPTED: restaurant, only if paid
  ACCEPTED --> READY: restaurant
  READY --> PICKED_UP: assigned rider
  PICKED_UP --> DELIVERED: assigned rider
  PLACED --> CANCELLED
  ACCEPTED --> CANCELLED
  READY --> CANCELLED: admin only
```

## Data model

```mermaid
erDiagram
  users ||--o| riders : "is a"
  users ||--o{ orders : "places or receives"
  riders ||--o{ orders : delivers
  orders ||--o{ offers : has
  riders ||--o{ offers : gets
  orders ||--o{ payment_events : has
  orders ||--o| dispatch_jobs : "waits in"
  riders ||--o| rider_locations : "last seen at"
```

| Table | Holds | Rule the database enforces |
|---|---|---|
| `users` | Login, role, saved location | Unique email |
| `riders` | Capacity and active orders | `active_count` is never above `capacity` |
| `orders` | Status, total, items, a time for each step | Unique (customer, idempotency key) |
| `offers` | Which rider was asked, and until when | At most one live offer per order |
| `payment_events` | Processed webhook ids | Each event id only once |
| `dispatch_jobs` | The queue | One job per order |
| `rider_locations` | Last saved positions | One row per rider |

The tables are created by the Flyway scripts in `src/main/resources/db/migration`.

## How the hard parts work

**No double assignment.** Every change locks the order row first and the rider row second, always in that order. While
holding both, `accept` checks the offer, the order and the rider's capacity again. The two database rules above catch the
case even if the code had a bug.

**Accepting after the timeout.** The expiry time is compared with the database clock after taking the locks. A late accept
gets 409 `OFFER_EXPIRED`, even if the worker has not moved the order on yet.

**The queue.** The job is written in the same transaction that makes the order READY, so an order cannot be READY without a
job. Workers take jobs with `FOR UPDATE SKIP LOCKED`, so they never take the same one, and jobs survive a crash. An order
that finds no rider in 15 minutes leaves the queue and shows up in `/api/ops/delays` as `NO_RIDER_AVAILABLE`.

**Location writes.** A ping changes only memory: a grid of about 1 km cells. Every 2 seconds the riders that sent pings are
saved to MySQL in one batch. A nearest-rider search reads only the cells near the restaurant.

**Payments.** The HMAC is checked on the raw body in constant time, and signatures older than 5 minutes are rejected. A
repeated event changes nothing. The amount must match the order total.

**AI support.** The model only chooses a tool. The tool reads the order, and the answer is built from that result. If the
model is slow, fails or is not configured, keyword rules choose the tool.

## Trade-offs

| Choice | Why | Cost |
|---|---|---|
| Locations in memory, not Redis GEO | Fast, and nothing extra to run | Only one instance. To scale out: Redis GEO and pub/sub |
| Queue in MySQL, not a message broker | The job and the order change commit together | Workers poll every 200 ms |
| SSE, not WebSocket | Data only flows from server to customer | A separate request is needed to send anything back |
| Row locks, not optimistic retries | Easy to reason about | Accepts for the same order wait for each other |
| Fixed sentences in support answers | The model cannot invent a status | Answers sound less natural, and are only in English |
| ETA from distance and average speed | No paid map service | Ignores traffic |
| Item prices come from the request | The brief has no menu | A real shop must look prices up |
