# Tomato: food delivery backend

Backend for a food delivery service in one city. Customers order and pay, the nearest free rider gets the order within seconds, and customers follow the rider live with an arrival time.

Built with Java 25, Spring Boot 4, PostgreSQL and Redis. API documentation: **`/docs`** on the running app.

- [How it works](#how-it-works)
- [Architecture](#architecture)
- [Run it on your computer](#run-it-on-your-computer)
- [API](#api)
- [Deploy to Vercel](#deploy-to-vercel)
- [Tests and simulator](#tests-and-simulator)
- [Design decisions](#design-decisions)
- [Known limits](#known-limits)

## How it works

1. A **customer** places an order. The total is always calculated from the restaurant's menu.
2. The **payment provider** (mocked) sends a signed webhook. The order becomes `ACCEPTED`.
3. The **restaurant** marks the order `READY`. This puts a job in the dispatch queue.
4. **Dispatch** offers the order to the nearest free rider, who has 30 seconds to accept. If they decline or do not answer, the next rider is asked.
5. The **rider** picks up and delivers. The customer sees the position and arrival time live.

```mermaid
stateDiagram-v2
    [*] --> PLACED: customer orders
    PLACED --> ACCEPTED: payment succeeded
    ACCEPTED --> READY: restaurant
    READY --> PICKED_UP: rider
    PICKED_UP --> DELIVERED: rider
    DELIVERED --> [*]
    PLACED --> CANCELLED
    ACCEPTED --> CANCELLED
    READY --> CANCELLED: restaurant only
    CANCELLED --> [*]
```

## Architecture

One application with clear modules. PostgreSQL holds everything that must never be lost. Redis holds what changes every few seconds.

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

### Dispatch: from ready to rider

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

**Why two riders can never get one order**

- Accept, decline, cancel and expiry all lock the order row first, so exactly one of them wins.
- A unique index in PostgreSQL allows only one live offer per order. Even a bug in our code could not break this.

**Why a rider is never over capacity**

- A place is reserved when the offer is made, not when it is accepted. Checking and reserving is one SQL statement.
- A database constraint also refuses more orders than the capacity.

**Why no order is lost**

- The job is saved in the same transaction as the `READY` status. If the app crashes, the job is still there after the restart.

### Live tracking

Every rider ping and every order change publishes an id on a Redis channel. Each running copy of the app listens and sends the new state to the customers connected to it. So it does not matter which copy the rider and the customer are connected to.

### Modules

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

## Run it on your computer

You need Java 25, PostgreSQL and Redis. On a Mac:

```bash
brew services start postgresql@17
brew services start redis
createdb tomato
```

Set two secrets and start the app. The tables are created automatically.

```bash
export JWT_SECRET=$(openssl rand -base64 48)
export PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test
export EVAL_ENABLED=true
./mvnw spring-boot:run
```

Then open http://localhost:8080/docs.

### Settings

| Variable | Needed | Meaning |
|---|---|---|
| `JWT_SECRET` | yes | Signs login tokens. Base64, at least 32 bytes |
| `PAYMENT_WEBHOOK_SECRET` | yes | Checks payment webhooks. The challenge requires `whsec_aiopen_r2_test` |
| `REDIS_URL` | in the cloud | Default `redis://localhost:6379` |
| `PGHOST_UNPOOLED`, `PGDATABASE`, `PGUSER`, `PGPASSWORD` | in the cloud | Default: local database `tomato` with your computer user name |
| `PGPORT`, `PGSSLMODE` | no | Default `5432` and `prefer` |
| `EVAL_ENABLED` | no | `true` turns on `POST /api/eval/actors`. Anyone can create accounts while it is on |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | no | Creates an admin at startup |
| `MOCK_PAYMENTS_ENABLED` | no | `POST /api/orders/{id}/pay` plays the payment provider. Default `true` |
| `SUPPORT_AI_ENABLED`, `ANTHROPIC_API_KEY` | no | Support answers written by Claude. Default: fixed rules, no AI |
| `RATE_LIMIT_API`, `RATE_LIMIT_AUTH`, `RATE_LIMIT_SUPPORT` | no | Requests per minute. Default 1200, 60, 20 |
| `DISPATCH_WORKERS`, `DISPATCH_IN_REQUESTS` | no | See [Vercel](#what-is-different-on-vercel). Default `4` and `false` |
| `TRACKING_MAX_CONNECTION` | no | Longest live stream, for example `270s`. Default: no limit |

## API

Everything is described at `/docs`. The most important calls:

| Who | Call |
|---|---|
| Anyone | `POST /api/auth/register`, `POST /api/auth/login` |
| Customer | `POST /api/orders` with header `Idempotency-Key` |
| Customer | `GET /api/orders/{id}`, `GET /api/orders/{id}/track` |
| Restaurant, rider, customer | `POST /api/orders/{id}/status` |
| Rider | `POST /api/riders/{id}/location` every 5 seconds |
| Rider | `GET /api/riders/{id}/offers`, `POST /api/riders/{id}/offers/{offerId}/accept` or `/decline` |
| Payment provider | `POST /api/payments/webhook` |
| Everyone logged in | `POST /api/support/ask` |
| Admin | `GET /api/ops/delays`, `GET /api/riders/nearby` |
| Tests | `POST /api/eval/actors` |

Send `Authorization: Bearer <token>`. JSON fields are in `snake_case`. Every error looks like this:

```json
{"error": {"code": "INVALID_TRANSITION", "message": "Order cannot move from PLACED to READY", "details": []}}
```

### Live tracking stream

`GET /api/orders/{id}/track` uses Server-Sent Events: the connection stays open and the server sends an event whenever something changes, and at least every 10 seconds.

```
data: {"order_id": "…", "status": "PICKED_UP", "rider": {"id": "…", "lat": 19.07, "lng": 72.87, "online": true, "last_seen": "…"}, "eta_minutes": 6, "estimated_delivery_at": "…", "updated_at": "…"}
```

- `rider` is `null` until one accepts. The arrival time is `null` once the order is delivered or cancelled.
- The server closes the stream after `DELIVERED` or `CANCELLED`. The client should then stop.
- If the stream ends earlier, connect again. The first event always holds the current state, so nothing is missed. Browsers do this by themselves.
- A browser's `EventSource` cannot send headers, so this one route also accepts `?token=<token>`.

```js
const events = new EventSource(`/api/orders/${id}/track?token=${token}`);
events.onmessage = (e) => {
  const update = JSON.parse(e.data);
  if (["DELIVERED", "CANCELLED"].includes(update.status)) events.close();
};
```

### Payment webhook

The header is `X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>`. The same event may be sent many times and is processed once.

## Deploy to Vercel

Vercel builds [`Dockerfile.vercel`](Dockerfile.vercel) and runs it as a container (a beta feature, available on the free plan). PostgreSQL comes from Neon and Redis from Upstash, both through the Vercel Marketplace.

1. **Push** this repository to GitHub.
2. **Import it:** on vercel.com choose **Add New → Project** and pick the repository. If it asks for a framework, choose **Container**. The app cannot start before steps 3 to 6 are done, so errors at this point are normal.
3. **Add PostgreSQL:** in the project open **Storage → Create Database → Neon**. Choose the region **Washington, D.C. (us-east-1)**, the free plan, and connect it to the project. Keep the variable prefix empty.
4. **Add Redis:** the same way, choose **Upstash → Redis** in **us-east-1**. This sets `REDIS_URL`.
5. **Add the settings** under **Settings → Environment Variables**, for Production:

   | Name | Value |
   |---|---|
   | `JWT_SECRET` | the output of `openssl rand -base64 48` |
   | `PAYMENT_WEBHOOK_SECRET` | `whsec_aiopen_r2_test` |
   | `EVAL_ENABLED` | `true` |
   | `ADMIN_EMAIL`, `ADMIN_PASSWORD` | your choice, optional |

   Check that `PGHOST_UNPOOLED`, `PGDATABASE`, `PGUSER`, `PGPASSWORD` and `REDIS_URL` are in the list too.
6. **Deploy again:** **Deployments → ⋯ → Redeploy**.
7. **Check it:** `https://<your-project>.vercel.app/health` and `/docs`. Then run a small simulation:

   ```bash
   python3 simulator/simulate.py --url https://<your-project>.vercel.app --orders 20 --riders 10
   ```

Vercel runs containers in Washington by default, so the databases should be there too. Every request makes several database calls, and a distant database would make all of them slow.

### What is different on Vercel

| Vercel does this | So the app does this |
|---|---|
| Pauses the app when no request is open | Dispatch runs inside requests (`DISPATCH_IN_REQUESTS=true`): when an order becomes ready, a rider pings, or a rider checks offers. Riders ping every 5 seconds, so if anyone can take an order, there are requests |
| Stops the app after 5 minutes without requests | Nothing is lost, because jobs, orders and positions are in PostgreSQL and Redis. The next request starts the app again and waits for that |
| Ends every request after 5 minutes (free plan) | Tracking streams end cleanly after 270 seconds, and the client reconnects |
| May run several copies | Every copy can do everything. Database locks keep them from taking the same job |

`Dockerfile.vercel` already contains these settings.

### If something goes wrong

Open **Logs** in the Vercel project.

| Message | Fix |
|---|---|
| `Could not resolve placeholder 'JWT_SECRET'` | The variable is missing. Add it and redeploy |
| `Connection to localhost:5432 refused` | Neon is not connected, or has a variable prefix |
| `Unable to connect to Redis` | `REDIS_URL` is missing. Copy it from Upstash. It starts with `rediss://` |
| A login page instead of the API | You opened a preview address. Use the production address |

## Tests and simulator

**Race tests** use a real PostgreSQL and Redis, and their own database:

```bash
createdb tomato_test
./mvnw test
```

They cover many orders for one rider, repeated accepts, and accept against decline, cancel and expiry at the same moment.

**The simulator** plays customers, restaurants, the payment provider and moving riders through the public API. The app must run with `EVAL_ENABLED=true`.

```bash
python3 simulator/simulate.py
```

By default it uses 200 orders and 100 riders and takes about 3 minutes. At the end it checks that every order arrived, no order had two riders, and no rider was over capacity.

Result on one MacBook: 200 of 200 delivered, every offer made within 0.2 seconds of the order being ready.

## Design decisions

| Decision | Why |
|---|---|
| Queue in PostgreSQL, not RabbitMQ | The job and the order status are saved together, so they can never disagree. 50,000 orders a day is less than one per second on average, which PostgreSQL handles easily |
| Rider positions only in Redis | Positions arrive every 5 seconds and are outdated just as fast. Redis finds the nearest riders directly |
| Server-Sent Events, not WebSocket | Updates only go from server to customer. It is plain HTTP, and browsers reconnect automatically |
| Offer with 30 seconds to answer | Riders can say no, and a silent phone does not block the order |
| AI only writes the support answer | Facts come from database lookups. Without AI, or if it fails, fixed rules answer |
| One application | Easy to run and deploy. The modules are separate, so one can be moved out later |

## Known limits

- The arrival time uses straight-line distance and an average speed, not real roads or traffic.
- A rider delivers orders one after the other. Combining two orders into one route is not built.
- Payments are mocked.
- The free plans of Vercel, Neon and Upstash have monthly limits. Upstash allows 500,000 commands, and one full simulation used about 30,000 to 75,000. Use a small one against the deployed app.
