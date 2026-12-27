# Architecture

How the Tomato backend works inside, and why. To run or deploy it, see the [README](README.md).

- [Overview](#overview)
- [Data model](#data-model)
- [Order states](#order-states)
- [Dispatch](#dispatch)
- [Offer timeout](#offer-timeout)
- [Rider locations](#rider-locations)
- [Live tracking](#live-tracking)
- [Orders and payments happen once](#orders-and-payments-happen-once)
- [Support answers](#support-answers)
- [When something fails](#when-something-fails)
- [Deployment](#deployment)
- [Modules](#modules)
- [Design decisions](#design-decisions)
- [What limits growth](#what-limits-growth)

## Overview

One Spring Boot application with clear modules and two stores:

- **PostgreSQL** holds everything that must never be lost: orders, payments, offers, rider capacity and the dispatch queue.
- **Redis** holds what changes every few seconds: rider positions, tracking news and rate limit counters.

```mermaid
flowchart TB
    customer([Customer app])
    restaurant([Restaurant app])
    rider([Rider app])
    provider([Payment provider])

    subgraph app [Spring Boot application]
        security[Login, roles, rate limit]
        orders[Order API]
        payments[Payment webhook]
        location[Rider locations]
        dispatch[Dispatch]
        tracking[Live tracking]
        support[Support and delay report]
    end

    postgres[(PostgreSQL<br/>orders, offers, dispatch queue,<br/>rider capacity, payments)]
    redis[(Redis<br/>rider positions, tracking news,<br/>rate limit counters)]
    claude[Claude API<br/>optional]

    customer --> security
    restaurant --> security
    rider --> security
    security --> orders
    security --> location
    security --> support
    provider -->|signed request| payments
    tracking -.->|live updates| customer

    orders --> postgres
    payments --> postgres
    location --> redis
    dispatch -->|takes jobs, saves offers| postgres
    dispatch -->|who is nearby?| redis
    redis -.->|something changed| tracking
    support --> postgres
    support -.-> claude
```

The application keeps no important state in memory, so several copies can run at the same time.

## Data model

```mermaid
erDiagram
    users ||--o{ orders : "places or delivers"
    users ||--o| restaurants : "manages"
    restaurants ||--o{ menu_items : "offers"
    restaurants ||--o{ orders : "prepares"
    orders ||--|{ order_items : "contains"
    orders ||--o{ payment_events : "is paid by"
    orders ||--o| dispatch_jobs : "waits in"
    orders ||--o{ offers : "is offered as"
    users ||--o{ offers : "receives"
    users ||--o| rider_loads : "has"

    orders {
        uuid id PK
        string status
        string payment_status
        uuid rider_id "empty until accepted"
        decimal total
        string idempotency_key "unique per customer"
    }
    offers {
        uuid id PK
        uuid order_id
        uuid rider_id
        string status
        timestamp expires_at
    }
    rider_loads {
        uuid rider_id PK
        int capacity
        int active_orders
    }
    dispatch_jobs {
        uuid order_id PK
        timestamp run_at
    }
    payment_events {
        string id PK "from the provider"
        uuid order_id
        decimal amount
    }
```

The tables are linked by id. Three rules are enforced by the database itself, so a bug in the code cannot break them:

| Rule | How |
|---|---|
| An order has at most one live offer | Unique index on `offers(order_id)` where the status is `PENDING` or `ACCEPTED` ([schema.sql](src/main/resources/schema.sql)) |
| A rider never holds more orders than allowed | Check constraint: `active_orders between 0 and capacity` |
| One idempotency key makes one order | Unique constraint on `(customer_id, idempotency_key)` |

## Order states

`PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`, or `CANCELLED` before pickup.

All allowed changes are in one place, `OrderStatus.canMoveTo`, and `Order.moveTo` is the only way to change the status. Anything else is refused with `409 INVALID_TRANSITION`. Every change locks the order row first, so two changes at the same time cannot mix.

## Dispatch

Dispatch starts when an order becomes `READY`.

```mermaid
sequenceDiagram
    participant K as Restaurant
    participant A as Order API
    participant P as PostgreSQL
    participant D as Dispatch
    participant G as Redis GEO
    participant R as Rider

    K->>A: status READY
    A->>P: save status and queue job together
    D->>P: take one job (SKIP LOCKED)
    D->>G: online riders near the restaurant
    G-->>D: nearest first
    D->>P: reserve a place, save the offer
    R->>A: GET offers
    A-->>R: offer, valid for 30 seconds
    alt accepts
        R->>A: accept
        A->>P: lock the order, set the rider
    else declines or stays silent
        D->>P: close the offer, free the place, try the next rider
    end
```

The nearest **free** rider within 5 km is chosen. Riders who are full, offline, or let this order pass in the last 60 seconds are skipped. If nobody is free, the job runs again after 2 seconds.

### Why two riders can never get one order

1. **One worker per job.** Workers take jobs with `FOR UPDATE SKIP LOCKED`. Each gets a different job and nobody waits.
2. **One change at a time.** Accept, decline, cancel and expiry all lock the order row first, so exactly one of them wins. The others then see the new state.
3. **The database refuses it.** The unique index above allows only one live offer per order.

### Why a rider is never over capacity

A place is reserved when the offer is **made**, not when it is accepted. Checking and reserving is one statement:

```sql
insert into rider_loads (rider_id, capacity, active_orders) values (?, ?, 1)
on conflict (rider_id) do update set active_orders = rider_loads.active_orders + 1
where rider_loads.active_orders < rider_loads.capacity
```

If it changes no row, another order took the last place, and dispatch searches again. The place is freed on decline, expiry, cancellation and delivery.

### Why there are no deadlocks

Dispatch always locks in the same order (job, order, rider) and reserves only one rider per transaction.

## Offer timeout

An offer is valid for 30 seconds.

| Situation | Result |
|---|---|
| Rider accepts in time | The order gets this rider |
| Rider accepts after 30 seconds | `409 OFFER_CLOSED`. Accept checks `expires_at` itself, so this is true even if no worker has closed the offer yet |
| Accept and expiry at the same moment | Both need the order lock. The first one wins, the other sees the result |
| Rider sends the same accept again | Success again, counted once. So retrying after a lost connection is safe |
| Rider declines | The next rider is asked immediately |

When an offer ends without an accept, the rider's place is freed. This rider is not asked about the same order again for 60 seconds, so the next nearest rider gets it.

## Rider locations

Riders send their position every 5 seconds. This is the most frequent write in the system, so **positions are never written to PostgreSQL**.

| Redis key | Content |
|---|---|
| `riders:geo` | Positions of online riders, for "who is near this restaurant?" |
| `riders:seen` | Time of each rider's last ping |
| `rider:<id>` | Last known position, kept for one day |

- One Lua script updates all three in a single step.
- **Offline after 60 seconds:** before every search, riders without a recent ping are removed. So dispatch never picks an offline rider.
- **Load:** 2,000 riders make about 400 pings per second. One MacBook handled about 3,400 per second in a test with an earlier version of the ping code.
- **Data loss is harmless:** if Redis loses the positions, the next pings restore them within seconds.

## Live tracking

Customers follow an order with Server-Sent Events on `GET /api/orders/{id}/track`.

```mermaid
flowchart LR
    rider([Rider]) -->|ping| copy1[App copy 1]
    copy1 -->|position| redis[(Redis)]
    copy1 -->|publishes rider id| channel{{Channel: tracking}}
    channel --> copy1
    channel --> copy2[App copy 2]
    copy2 -->|new position and ETA| customer([Customer])
```

- Every ping and every order change publishes an id. Each copy of the app wakes the customers who follow it, so it does not matter which copy a customer is connected to.
- Order changes are published only **after** the database commit, so customers never see a state that is later undone.
- Every stream also refreshes every 10 seconds. This corrects any missed message.
- The arrival time is calculated from the remaining cooking time and the straight-line distance, with a factor for real roads, at 25 km/h.

## Orders and payments happen once

**Orders:** repeating a request with the same `Idempotency-Key` returns the same order, even when the requests arrive at the same moment. The same key with different content is refused with 422. The total always comes from the menu, never from the client.

**Payments:** the webhook checks the HMAC signature over the raw body. The event id and the order change are saved in one transaction, so a repeated event changes nothing. The amount must equal the order total. If the order was cancelled before the payment arrived, it is marked as refunded.

## Support answers

`POST /api/support/ask` never guesses. Facts come from database lookups (`SupportTools`), and users only see their own orders. With AI switched on, Claude chooses the lookups and writes the text. Without AI, or if it fails, fixed rules write the answer from the same data.

Delays are classified by fixed rules in `DelayClassifier`, for example `RESTAURANT_SLOW_PREP` or `NO_RIDER_AVAILABLE`.

## When something fails

| Failure | What happens |
|---|---|
| App crashes during dispatch | The transaction rolls back and the job stays in the queue. It was saved together with the `READY` status, so no order is lost |
| Redis is down | Orders and payments keep working. Location requests answer 503, rate limiting lets everyone in, and dispatch tries again until Redis is back. Only starting the app needs Redis |
| PostgreSQL is down | Requests fail, but nothing is half saved |
| Rider's phone goes silent | The offer expires after 30 seconds, and after 60 seconds the rider counts as offline |
| Claude is unavailable | Fixed rules answer |

## Deployment

```mermaid
flowchart LR
    clients([Apps]) -->|HTTPS| app
    subgraph vercel [Vercel]
        app[Container<br/>one or more copies]
    end
    app --> neon[(Neon<br/>PostgreSQL)]
    app --> upstash[(Upstash<br/>Redis)]
```

Dispatch can run in two ways, both using the same queue and the same locks:

| Mode | Where | How |
|---|---|---|
| Background workers | Normal servers and your own computer | `DispatchWorker` checks the queue all the time |
| Inside requests | Vercel | `RequestDispatcher` processes the queue when an order changes, a rider pings, or a rider checks offers |

The second mode exists because Vercel pauses the app when no request is open, which would freeze background workers. Riders ping every 5 seconds, so whenever somebody could take an order, there are requests.

## Modules

| Module | Main classes |
|---|---|
| Login and roles | `AuthController`, `JwtAuthFilter`, `SecurityConfig` |
| Orders | `OrderService`, `OrderStatus` (allowed status changes) |
| Payments | `PaymentController`, `PaymentService` |
| Rider locations | `RiderLocationService` |
| Dispatch | `DispatchService`, `OfferService`, `DispatchWorker`, `RequestDispatcher` |
| Tracking | `TrackingService`, `EtaCalculator` |
| Support and delays | `SupportService`, `SupportTools`, `ClaudeSupport`, `DelayClassifier` |
| Test accounts | `EvalService`, `EvalController` |

## Design decisions

| Decision | Why |
|---|---|
| Queue in PostgreSQL, not RabbitMQ | The job and the order status are saved together, so they can never disagree. 50,000 orders a day is less than one per second on average, which PostgreSQL handles easily |
| Rider positions only in Redis | Positions arrive every 5 seconds and are outdated just as fast. Redis finds the nearest riders directly |
| Server-Sent Events, not WebSocket | Updates only go from server to customer. It is plain HTTP, and browsers reconnect automatically |
| Offer with 30 seconds to answer | Riders can say no, and a silent phone does not block the order |
| AI only writes the support answer | Facts come from database lookups. Without AI, or if it fails, fixed rules answer |
| One application | Easy to run and deploy. The modules are separate, so one can be moved out later |

## What limits growth

50,000 orders a day is less than one per second on average, so there is a lot of room. These parts would need work first, in this order:

1. **Tracking channel:** every copy of the app hears every ping. Next step: one channel per zone or rider.
2. **One set of positions:** all riders are in one Redis key. Next step: one key per city or zone, which can then live on different Redis servers.
3. **Dispatch queue:** more workers can be added without changes. At a much larger size, split the queue by city.
