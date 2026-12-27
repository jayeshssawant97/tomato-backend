package com.tomato.backend.dispatch;

import com.tomato.backend.dto.CreateOrderRequest;
import com.tomato.backend.dto.Location;
import com.tomato.backend.dto.PaymentWebhookEvent;
import com.tomato.backend.entity.*;
import com.tomato.backend.exception.ApiException;
import com.tomato.backend.repository.DispatchJobRepository;
import com.tomato.backend.repository.MenuItemRepository;
import com.tomato.backend.repository.OfferRepository;
import com.tomato.backend.security.AuthUser;
import com.tomato.backend.service.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

// Real Postgres, real Redis and the real dispatch workers. Every test plays in its own random
// place on the map, so tests never see each other's riders and nothing has to be deleted.
@SpringBootTest
@ActiveProfiles("test")
class DispatchRaceTests {

    @Autowired EvalService accounts;
    @Autowired OrderService orderService;
    @Autowired OfferService offerService;
    @Autowired PaymentService paymentService;
    @Autowired RiderLocationService locations;
    @Autowired MenuItemRepository menu;
    @Autowired OfferRepository offers;
    @Autowired DispatchJobRepository jobs;
    @Autowired JdbcTemplate db;

    private final double lat = ThreadLocalRandom.current().nextDouble(-60, 60);
    private final double lng = ThreadLocalRandom.current().nextDouble(-170, 170);
    private final List<UUID> createdOrders = Collections.synchronizedList(new ArrayList<>());
    private final List<UUID> createdRiders = new ArrayList<>();

    @AfterEach
    void stopDispatching() {
        jobs.deleteAllByIdInBatch(createdOrders); // orders nobody took would be retried forever
    }

    @Test
    @DisplayName("40 orders at once, one rider: never more than the rider's capacity")
    void oneRiderIsNeverOverCapacity() throws Exception {
        UUID rider = rider(2, 0.001);
        List<Order> orders = paidOrders(40);

        together(orders.stream().map(o -> call(() -> ready(o))).toList());

        await().until(() -> offerService.open(rider).size() == 2);
        Thread.sleep(500); // give the workers time to do something wrong
        assertThat(offerService.open(rider)).hasSize(2);
        assertThat(load(rider)).isEqualTo(2);
        assertLoadsMatchOffers();
    }

    @Test
    @DisplayName("60 orders for exactly 60 places: each order gets one rider, each rider gets two orders")
    void everyOrderGetsExactlyOneRider() throws Exception {
        List<UUID> riders = IntStream.range(0, 30).mapToObj(i -> rider(2, 0.0005 * (i + 1))).toList();
        List<Order> orders = paidOrders(60);

        List<Callable<Object>> everybody = new ArrayList<>();
        orders.forEach(o -> everybody.add(call(() -> ready(o))));
        riders.forEach(r -> everybody.add(call(() -> acceptUntilFull(r, 2))));
        assertThat(together(everybody)).containsOnly("ok");

        assertThat(orders).allSatisfy(o -> assertThat(acceptedOffers(o)).isEqualTo(1));
        assertThat(riders).allSatisfy(r -> assertThat(load(r)).isEqualTo(2));
        assertLoadsMatchOffers();
    }

    @Test
    @DisplayName("READY sent 20 times at once: still only one offer")
    void repeatedReadyMakesOneOffer() throws Exception {
        rider(5, 0.001);
        rider(5, 0.002);
        Order order = paidOrders(1).getFirst();

        together(Collections.nCopies(20, call(() -> ready(order))));

        await().until(() -> liveOffers(order) == 1);
        Thread.sleep(500);
        assertThat(allOffers(order)).isEqualTo(1);
    }

    @Test
    @DisplayName("Rider taps accept 20 times at once: accepted once, one place used")
    void repeatedAcceptCountsOnce() throws Exception {
        UUID rider = rider(2, 0.001);
        Order order = readyOrder();
        UUID offer = waitForOffer(rider, order);

        List<String> results = together(Collections.nCopies(20, call(() -> offerService.accept(offer, rider))));

        assertThat(results).containsOnly("ok");
        assertThat(load(rider)).isEqualTo(1);
        assertThat(riderOf(order)).isEqualTo(rider);
    }

    @RepeatedTest(10)
    @DisplayName("Accept and decline at once: exactly one wins")
    void acceptAgainstDecline() throws Exception {
        UUID rider = rider(2, 0.001);
        Order order = readyOrder();
        UUID offer = waitForOffer(rider, order);

        List<String> results = together(List.of(
                call(() -> offerService.accept(offer, rider)),
                call(() -> offerService.decline(offer, rider))));

        assertThat(results).containsExactlyInAnyOrder("ok", "OFFER_CLOSED");
        boolean accepted = results.getFirst().equals("ok");
        assertThat(riderOf(order)).isEqualTo(accepted ? rider : null);
        assertThat(load(rider)).isEqualTo(accepted ? 1 : 0);
    }

    @Test
    @DisplayName("Accept while the restaurant cancels: the rider's place is always free again")
    void acceptAgainstCancel() throws Exception {
        UUID rider = rider(20, 0.001);
        List<Order> orders = paidOrders(20);
        together(orders.stream().map(o -> call(() -> ready(o))).toList());
        await().until(() -> offerService.open(rider).size() == 20);

        // For each order the accept starts between 50 ms before and 50 ms after the cancel
        List<Callable<Object>> accepts = new ArrayList<>();
        List<Callable<Object>> cancels = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Order order = orders.get(i);
            UUID offer = waitForOffer(rider, order);
            long acceptAfter = i * 5L;
            accepts.add(call(() -> {
                Thread.sleep(acceptAfter);
                offerService.accept(offer, rider);
            }));
            cancels.add(call(() -> {
                Thread.sleep(50);
                move(order, OrderStatus.CANCELLED);
            }));
        }
        List<Callable<Object>> both = new ArrayList<>(accepts);
        both.addAll(cancels);
        List<String> results = together(both);

        assertThat(results.subList(0, 20)).contains("ok", "OFFER_CLOSED"); // each side won sometimes
        assertThat(results.subList(20, 40)).containsOnly("ok");
        assertThat(load(rider)).isZero();
        assertThat(offerService.open(rider)).isEmpty();
    }

    @Test
    @DisplayName("Accept at the moment the offer expires: the order never has two riders")
    void acceptAgainstExpiry() throws Exception {
        UUID near = rider(20, 0.001);
        UUID far = rider(20, 0.01);
        List<Order> orders = paidOrders(20);
        together(orders.stream().map(o -> call(() -> ready(o))).toList());
        await().until(() -> offerService.open(near).size() == 20);

        // Spread the accepts from 50 ms before to 50 ms after the end of each offer
        List<Callable<Object>> accepts = new ArrayList<>();
        List<Offer> open = offerService.open(near);
        for (int i = 0; i < open.size(); i++) {
            Offer offer = open.get(i);
            Instant moment = offer.getExpiresAt().plusMillis(i * 5L - 50);
            accepts.add(call(() -> {
                Thread.sleep(Math.max(0, Duration.between(Instant.now(), moment).toMillis()));
                offerService.accept(offer.getId(), near);
            }));
        }
        List<String> results = together(accepts);

        assertThat(results).contains("ok", "OFFER_CLOSED"); // both sides of the race really happened
        long accepted = results.stream().filter("ok"::equals).count();
        await().until(() -> offerService.open(far).size() == 20 - accepted);
        assertThat(orders).allSatisfy(o -> assertThat(liveOffers(o)).isEqualTo(1));
        assertThat(load(near)).isEqualTo((int) accepted);
        assertLoadsMatchOffers();
    }

    @Test
    @DisplayName("The nearest rider is asked first, and the next one when the first is full")
    void nearestFreeRiderFirst() {
        UUID far = rider(1, 0.01);
        UUID near = rider(1, 0.001);

        assertThat(waitForOffer(near, readyOrder())).isNotNull();
        assertThat(offerService.open(far)).isEmpty();
        assertThat(waitForOffer(far, readyOrder())).isNotNull();
    }

    @Test
    @DisplayName("Even if our code were wrong, Postgres refuses a second live offer for an order")
    void databaseRefusesTwoLiveOffers() {
        UUID order = UUID.randomUUID();
        Instant now = Instant.now();
        Offer first = offers.save(new Offer(order, UUID.randomUUID(), 1, now, now.plusSeconds(1)));

        assertThatThrownBy(() -> offers.save(new Offer(order, UUID.randomUUID(), 1, now, now.plusSeconds(1))))
                .isInstanceOf(DataIntegrityViolationException.class);
        offers.delete(first);
    }

    // ---- Helpers ----

    private interface Action { void run() throws Exception; }

    private static Callable<Object> call(Action action) {
        return () -> { action.run(); return null; };
    }

    // Starts all actions at the same moment. Each result is "ok" or our error code.
    private static List<String> together(List<Callable<Object>> actions) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService threads = Executors.newFixedThreadPool(actions.size())) {
            List<Future<String>> running = actions.stream().map(action -> threads.submit(() -> {
                start.await();
                try {
                    action.call();
                    return "ok";
                } catch (ApiException e) {
                    return e.getCode();
                }
            })).toList();
            start.countDown();
            List<String> results = new ArrayList<>();
            for (Future<String> r : running) {
                results.add(r.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    // One rider, online, this many degrees north of the restaurant (0.001 is about 110 m)
    private UUID rider(int capacity, double north) {
        UUID id = accounts.createRiders(1, capacity).getFirst().getId();
        locations.ping(id, lat + north, lng);
        createdRiders.add(id);
        return id;
    }

    private Order readyOrder() {
        Order order = paidOrders(1).getFirst();
        ready(order);
        return order;
    }

    private List<Order> paidOrders(int count) {
        Location here = new Location(lat, lng);
        UUID restaurant = accounts.createRestaurants(1, here).getFirst().getId();
        UUID customer = accounts.createCustomers(1).getFirst().getId();
        UUID item = menu.findByRestaurantIdOrderByName(restaurant).getFirst().getId();
        return IntStream.range(0, count).mapToObj(i -> {
            Order order = orderService.create(customer, "key-" + i, new CreateOrderRequest(
                    restaurant, List.of(new CreateOrderRequest.Item(item, 1)), here));
            createdOrders.add(order.getId());
            paymentService.handle(new PaymentWebhookEvent("evt-" + order.getId(), "payment.succeeded",
                    new PaymentWebhookEvent.Data(order.getId(), order.getTotal())));
            return order;
        }).toList();
    }

    private void ready(Order order) {
        move(order, OrderStatus.READY);
    }

    private void move(Order order, OrderStatus next) {
        orderService.changeStatus(order.getId(), next,
                new AuthUser(order.getRestaurantId(), "restaurant@eval.test", User.Role.RESTAURANT));
    }

    private void acceptUntilFull(UUID rider, int places) throws InterruptedException {
        Set<UUID> taken = new HashSet<>();
        Instant giveUp = Instant.now().plusSeconds(20);
        while (taken.size() < places && Instant.now().isBefore(giveUp)) {
            for (Offer offer : offerService.open(rider)) {
                try {
                    offerService.accept(offer.getId(), rider);
                    taken.add(offer.getId());
                } catch (ApiException e) {
                    // It ran out just now. The order comes back to somebody.
                }
            }
            Thread.sleep(20);
        }
    }

    private UUID waitForOffer(UUID rider, Order order) {
        return await().until(() -> offerService.open(rider).stream()
                .filter(o -> o.getOrderId().equals(order.getId())).map(Offer::getId).findFirst(),
                Optional::isPresent).orElseThrow();
    }

    private int count(String sql, Object... args) {
        return Objects.requireNonNull(db.queryForObject(sql, Integer.class, args));
    }

    private int allOffers(Order order) {
        return count("select count(*) from offers where order_id = ?", order.getId());
    }

    private int liveOffers(Order order) {
        return count("select count(*) from offers where order_id = ? and status in ('PENDING', 'ACCEPTED')",
                order.getId());
    }

    private int acceptedOffers(Order order) {
        return count("select count(*) from offers where order_id = ? and status = 'ACCEPTED'", order.getId());
    }

    private int load(UUID rider) {
        return count("select active_orders from rider_loads where rider_id = ?", rider);
    }

    private UUID riderOf(Order order) {
        return db.queryForObject("select rider_id from orders where id = ?", UUID.class, order.getId());
    }

    // The counter must equal what the rider really holds. Only for tests without cancelled orders.
    private void assertLoadsMatchOffers() {
        assertThat(createdRiders).allSatisfy(r -> assertThat(load(r)).isEqualTo(count(
                "select count(*) from offers where rider_id = ? and status in ('PENDING', 'ACCEPTED')", r)));
    }
}
