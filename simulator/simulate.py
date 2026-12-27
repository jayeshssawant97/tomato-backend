#!/usr/bin/env python3
"""Simulates a busy evening: 200 orders and 100 moving riders, all through the public API.

The app must run with EVAL_ENABLED=true. Needs only Python 3.9+, nothing to install.

    python3 simulator/simulate.py
    python3 simulator/simulate.py --url https://my-app.example.com --orders 50 --riders 20

At the end it checks the promises of the brief, and exits with code 1 if one was broken:
every order delivered, no order accepted by two riders, no rider over capacity.
"""
import argparse
import hashlib
import hmac
import http.client
import json
import math
import os
import random
import statistics
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid

METERS_PER_DEGREE = 111_320


def options():
    p = argparse.ArgumentParser(description="Food delivery simulator")
    p.add_argument("--url", default="http://localhost:8080")
    p.add_argument("--orders", type=int, default=200)
    p.add_argument("--riders", type=int, default=100)
    p.add_argument("--restaurants", type=int, default=10)
    p.add_argument("--customers", type=int, default=50)
    p.add_argument("--capacity", type=int, default=2, help="orders per rider")
    p.add_argument("--order-seconds", type=float, default=60, help="orders arrive over this many seconds")
    p.add_argument("--ping", type=float, default=5, help="seconds between rider positions")
    p.add_argument("--speedup", type=float, default=10, help="riders move this many times faster than 25 km/h")
    p.add_argument("--trackers", type=int, default=20, help="orders followed live over SSE")
    p.add_argument("--near", help="city centre as lat,lng (default: a random place, so runs do not mix)")
    p.add_argument("--timeout", type=float, default=600, help="give up after this many seconds")
    return p.parse_args()


class Problem(Exception):
    def __init__(self, status, body):
        super().__init__(f"HTTP {status}: {body}")
        self.status = status


def request(method, path, token=None, body=None, headers=None):
    data = body if isinstance(body, bytes) else None if body is None else json.dumps(body).encode()
    headers = {"Content-Type": "application/json", **(headers or {})}
    if token:
        headers["Authorization"] = "Bearer " + token
    return urllib.request.Request(opt.url.rstrip("/") + "/api" + path, data, headers, method=method)


def call(method, path, token=None, body=None, headers=None):
    # Repeating is safe: the API treats a repeated request as the same one (test accounts are just spare)
    for attempt in range(4):
        try:
            with urllib.request.urlopen(request(method, path, token, body, headers), timeout=20) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            text = e.read().decode(errors="replace")[:300]
            if e.code not in (429, 502, 503, 504) or attempt == 3:
                raise Problem(e.code, text) from None
        except (urllib.error.URLError, ConnectionError, TimeoutError):
            if attempt == 3:
                raise
        time.sleep(1 + attempt)


def offset(place, max_meters):
    """A random point at most this far away."""
    distance, angle = max_meters * math.sqrt(random.random()), random.uniform(0, 2 * math.pi)
    return (place[0] + distance * math.cos(angle) / METERS_PER_DEGREE,
            place[1] + distance * math.sin(angle) / (METERS_PER_DEGREE * math.cos(math.radians(place[0]))))


def meters(a, b):
    return math.hypot((a[0] - b[0]) * METERS_PER_DEGREE,
                      (a[1] - b[1]) * METERS_PER_DEGREE * math.cos(math.radians(a[0])))


class Stats:
    """What the simulator has seen. All threads write here, so every change takes the lock."""

    def __init__(self):
        self.lock = threading.Lock()
        self.placed = self.ready = self.picked_up = self.delivered = 0
        self.declined = self.ignored = self.too_late = 0
        self.ready_at, self.first_offer, self.accepted_by = {}, {}, {}
        self.max_held = self.tracked = self.positions_seen = 0
        self.errors, self.broken = [], []

    def add(self, name):
        with self.lock:
            setattr(self, name, getattr(self, name) + 1)

    def error(self, text):
        with self.lock:
            self.errors.append(text)

    def accepted(self, order_id, rider_id):
        with self.lock:
            other = self.accepted_by.setdefault(order_id, rider_id)
            if other != rider_id:
                self.broken.append(f"order {order_id} was accepted by two riders: {other} and {rider_id}")

    def holding(self, rider_id, count):
        with self.lock:
            self.max_held = max(self.max_held, count)
            if count > opt.capacity:
                self.broken.append(f"rider {rider_id} held {count} orders, capacity is {opt.capacity}")


def run_order(number, restaurant, customer):
    """The customer orders and pays. The kitchen cooks. Some customers watch the map."""
    dropoff = offset(restaurant["place"], 2000)
    order = call("POST", "/orders", customer["token"], {
        "restaurant_id": restaurant["id"],
        "items": [{"menu_item_id": random.choice(restaurant["menu"])["id"], "quantity": random.randint(1, 3)}],
        "dropoff": {"lat": dropoff[0], "lng": dropoff[1]}}, {"Idempotency-Key": str(uuid.uuid4())})
    stats.add("placed")
    dropoffs[order["id"]] = (restaurant["place"], dropoff)
    pay(order)
    if number < opt.trackers:
        threading.Thread(target=guarded, args=(track, order["id"], customer["token"]), daemon=True).start()
    time.sleep(random.uniform(1, 5))  # cooking
    with stats.lock:
        stats.ready_at[order["id"]] = time.time()
    call("POST", f"/orders/{order['id']}/status", restaurant["token"], {"status": "READY"})
    stats.add("ready")


def pay(order):
    """Plays the payment provider: a webhook signed with the shared secret."""
    body = json.dumps({"id": "sim-" + order["id"], "type": "payment.succeeded",
                       "data": {"order_id": order["id"], "amount": order["total"]}}).encode()
    now = int(time.time())
    signature = hmac.new(SECRET.encode(), f"{now}.".encode() + body, hashlib.sha256).hexdigest()
    call("POST", "/payments/webhook", None, body, {"X-Signature": f"t={now},v1={signature}"})


def track(order_id, token):
    """Follows one order over SSE until the server ends the stream."""
    last = None
    while not stop.is_set():
        try:
            with urllib.request.urlopen(request("GET", f"/orders/{order_id}/track", token), timeout=30) as stream:
                for line in stream:
                    if line.startswith(b"data:"):
                        last = json.loads(line[5:])
                        if last["rider"] and last["rider"]["lat"] is not None:
                            stats.add("positions_seen")
        except (OSError, http.client.HTTPException) as e:
            if isinstance(e, urllib.error.HTTPError) and e.code < 500:
                raise
        if last and last["status"] in ("DELIVERED", "CANCELLED"):
            stats.add("tracked")
            return
        stop.wait(1)  # the stream ended early (hosts limit its length): connect again, like a browser


class Rider:
    def __init__(self, actor, place):
        self.id, self.token, self.place = actor["id"], actor["token"], place
        self.jobs = []  # accepted orders: [order id, picked up?]
        self.ignoring = set()
        self.moved_at = time.time()

    def ping(self):
        call("POST", f"/riders/{self.id}/location", self.token, {"lat": self.place[0], "lng": self.place[1]})

    def run(self):
        time.sleep(random.uniform(0, 1))
        next_ping = time.time() + random.uniform(0, opt.ping)  # so riders do not all ping together
        while not stop.is_set():
            try:
                self.move()
                if time.time() >= next_ping:
                    self.ping()
                    next_ping = time.time() + opt.ping
                self.answer_offers()
            except Exception as e:
                stats.error(f"rider {self.id}: {e}")
            stop.wait(1)

    def answer_offers(self):
        offers = call("GET", f"/riders/{self.id}/offers", self.token)["offers"]
        stats.holding(self.id, len(offers) + len(self.jobs))
        for offer in offers:
            order_id, offer_id = offer["order_id"], offer["offer_id"]
            with stats.lock:
                stats.first_offer.setdefault(order_id, time.time())
            if offer_id in self.ignoring or order_id not in dropoffs:
                continue
            mood = random.random()
            if mood < 0.03:  # does not look at the phone: the offer runs out after 30 s
                self.ignoring.add(offer_id)
                stats.add("ignored")
                continue
            answer = "decline" if mood < 0.10 else "accept"
            try:
                call("POST", f"/riders/{self.id}/offers/{offer_id}/{answer}", self.token)
            except Problem as e:
                if e.status != 409:
                    raise
                stats.add("too_late")
                continue
            if answer == "decline":
                stats.add("declined")
            else:
                stats.accepted(order_id, self.id)
                self.jobs.append([order_id, False])

    def move(self):
        """Rides towards the restaurant, then to the customer, one order after the other."""
        now = time.time()
        left = 25 / 3.6 * opt.speedup * (now - self.moved_at)
        self.moved_at = now
        while self.jobs and left > 0:
            order_id, picked_up = self.jobs[0]
            target = dropoffs[order_id][1 if picked_up else 0]
            distance = meters(self.place, target)
            if distance > left:
                part = left / distance
                self.place = tuple(a + (b - a) * part for a, b in zip(self.place, target))
                return
            self.place, left = target, left - distance
            call("POST", f"/orders/{order_id}/status", self.token,
                 {"status": "DELIVERED" if picked_up else "PICKED_UP"})
            if picked_up:
                self.jobs.pop(0)
                stats.add("delivered")
            else:
                self.jobs[0][1] = True
                stats.add("picked_up")


def guarded(work, *args):
    try:
        work(*args)
    except Exception as e:
        stats.error(f"{work.__name__}: {e}")


def create_actors(centre):
    def create(place, **counts):
        return call("POST", "/eval/actors", None, {"riders": 0, "restaurants": 0, "customers": 0,
                    "near": {"lat": place[0], "lng": place[1]}, "rider_capacity": opt.capacity, **counts})

    people = create(centre, riders=opt.riders, customers=opt.customers)
    restaurants = []
    for _ in range(opt.restaurants):  # one call each, because every restaurant opens somewhere else
        place = offset(centre, 1500)
        restaurant = create(place, restaurants=1)["restaurants"][0]
        menu = call("GET", f"/restaurants/{restaurant['id']}/menu", people["customers"][0]["token"])
        restaurants.append({**restaurant, "place": place, "menu": menu})
    return [Rider(r, offset(centre, 2500)) for r in people["riders"]], restaurants, people["customers"]


def report(took):
    waits = sorted(stats.first_offer[o] - t for o, t in stats.ready_at.items() if o in stats.first_offer)
    print(f"\nFinished in {took:.0f} s")
    print(f"  Orders      {stats.placed} placed, {stats.ready} ready, {stats.delivered} delivered")
    print(f"  Offers      {stats.declined} declined, {stats.ignored} ignored, {stats.too_late} answered too late")
    if waits:
        print(f"  First offer {statistics.median(waits):.1f} s after READY (median), "
              f"{waits[int(len(waits) * .95)]:.1f} s (95%), {waits[-1]:.1f} s (slowest). "
              "Riders look once a second")
    print(f"  Tracking    {stats.tracked} of {min(opt.trackers, opt.orders)} followed to the end, "
          f"{stats.positions_seen} rider positions received")

    checks = [
        ("every order delivered", stats.delivered == opt.orders),
        ("no order accepted by two riders", not any("two riders" in b for b in stats.broken)),
        (f"no rider above {opt.capacity} orders (highest seen: {stats.max_held})",
         not any("capacity" in b for b in stats.broken)),
        ("every tracked order followed to the end", stats.tracked == min(opt.trackers, opt.orders)),
        ("no unexpected errors", not stats.errors),
    ]
    print()
    for name, good in checks:
        print(("  PASS  " if good else "  FAIL  ") + name)
    for text in (stats.broken + stats.errors)[:10]:
        print("        " + text)
    return all(good for _, good in checks)


def main():
    centre = tuple(float(x) for x in opt.near.split(",")) if opt.near \
        else (random.uniform(8, 30), random.uniform(70, 88))
    print(f"{opt.orders} orders, {opt.riders} riders, {opt.restaurants} restaurants "
          f"around {centre[0]:.4f},{centre[1]:.4f} on {opt.url}")
    try:
        riders, restaurants, customers = create_actors(centre)
    except Problem as e:
        sys.exit("Start the app with EVAL_ENABLED=true first." if e.status == 404 else f"Could not start: {e}")
    except OSError as e:
        sys.exit(f"Cannot reach {opt.url}: {e}")

    for rider in riders:
        rider.ping()  # everybody is online before the first order
        rider.moved_at = time.time()
    started = time.time()
    for rider in riders:
        threading.Thread(target=rider.run, daemon=True).start()
    timers = []
    for i in range(opt.orders):
        timer = threading.Timer(random.uniform(0, opt.order_seconds), guarded,
                                (run_order, i, random.choice(restaurants), random.choice(customers)))
        timer.daemon = True
        timer.start()
        timers.append(timer)

    try:
        while stats.delivered < opt.orders and time.time() - started < opt.timeout:
            time.sleep(5)
            print(f"  {time.time() - started:4.0f} s   placed {stats.placed:4}   ready {stats.ready:4}   "
                  f"picked up {stats.picked_up:4}   delivered {stats.delivered:4}", flush=True)
        time.sleep(2)  # the last tracking updates
    except KeyboardInterrupt:
        print("\nStopped early")
    stop.set()
    sys.exit(0 if report(time.time() - started) else 1)


opt = options()
SECRET = os.environ.get("PAYMENT_WEBHOOK_SECRET", "whsec_aiopen_r2_test")  # the brief's public test secret
stats, stop, dropoffs = Stats(), threading.Event(), {}

if __name__ == "__main__":
    main()
