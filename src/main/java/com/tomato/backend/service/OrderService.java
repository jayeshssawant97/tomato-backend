package com.tomato.backend.service;

import com.tomato.backend.dto.CreateOrderRequest;
import com.tomato.backend.entity.*;
import com.tomato.backend.exception.ApiException;
import com.tomato.backend.repository.MenuItemRepository;
import com.tomato.backend.repository.OrderRepository;
import com.tomato.backend.repository.RestaurantRepository;
import com.tomato.backend.security.AuthUser;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class OrderService {

    private final OrderRepository orders;
    private final RestaurantRepository restaurants;
    private final MenuItemRepository menuItems;
    private final OfferService offerService;

    public OrderService(OrderRepository orders, RestaurantRepository restaurants,
                        MenuItemRepository menuItems, OfferService offerService) {
        this.orders = orders;
        this.restaurants = restaurants;
        this.menuItems = menuItems;
        this.offerService = offerService;
    }

    // Not @Transactional on purpose: after a unique-key clash we must read in a new transaction
    public Order create(UUID customerId, String idempotencyKey, CreateOrderRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 255) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED",
                    "Send an Idempotency-Key header of 1 to 255 characters");
        }
        String hash = sha256(request.toString());

        Optional<Order> existing = orders.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), hash);
        }

        Order order = new Order(customerId, request.restaurantId(), priceItems(request),
                request.dropoff().lat(), request.dropoff().lng(), idempotencyKey, hash);
        try {
            return orders.saveAndFlush(order);
        } catch (DataIntegrityViolationException e) {
            // A parallel request with the same key won the race: return its order
            return replay(orders.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey)
                    .orElseThrow(() -> e), hash);
        }
    }

    public Order get(UUID orderId, AuthUser user) {
        Order order = orders.findById(orderId).orElseThrow(this::notFound);
        requireParticipant(order, user);
        return order;
    }

    @Transactional
    public Order changeStatus(UUID orderId, OrderStatus next, AuthUser user) {
        Order order = orders.findForUpdate(orderId).orElseThrow(this::notFound);
        requireParticipant(order, user);
        requireRoleFor(next, user);

        if (order.getStatus() == next) {
            return order; // a retry of the same change is harmless
        }
        if (!order.getStatus().canMoveTo(next)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_TRANSITION",
                    "Order cannot move from " + order.getStatus() + " to " + next);
        }
        if (next == OrderStatus.ACCEPTED && order.getPaymentStatus() != PaymentStatus.PAID) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_REQUIRED",
                    "Order cannot be accepted before payment succeeds");
        }
        if (next == OrderStatus.PICKED_UP && order.getRiderId() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "NO_RIDER_ASSIGNED",
                    "Order has no rider yet");
        }
        if (next == OrderStatus.CANCELLED) {
            if (user.role() == User.Role.CUSTOMER && order.getStatus() == OrderStatus.READY) {
                throw new ApiException(HttpStatus.CONFLICT, "CANCEL_NOT_ALLOWED",
                        "The food is ready, so the order can no longer be cancelled");
            }
            if (order.getPaymentStatus() == PaymentStatus.PAID) {
                order.setPaymentStatus(PaymentStatus.REFUNDED);
            }
        }

        order.moveTo(next);
        switch (next) {
            case READY -> offerService.orderReady(order);
            case DELIVERED -> offerService.orderDelivered(order);
            case CANCELLED -> offerService.orderCancelled(order);
            default -> { }
        }
        return order;
    }

    // Prices always come from our menu, never from the client
    private List<OrderItem> priceItems(CreateOrderRequest request) {
        if (!restaurants.existsById(request.restaurantId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "Restaurant not found");
        }
        Set<UUID> ids = request.items().stream()
                .map(CreateOrderRequest.Item::menuItemId).collect(Collectors.toSet());
        Map<UUID, MenuItem> menu = menuItems.findAllById(ids).stream()
                .filter(m -> m.getRestaurantId().equals(request.restaurantId()))
                .collect(Collectors.toMap(MenuItem::getId, m -> m));

        return request.items().stream().map(item -> {
            MenuItem m = menu.get(item.menuItemId());
            if (m == null) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "MENU_ITEM_NOT_FOUND",
                        "Item " + item.menuItemId() + " is not on this restaurant's menu");
            }
            return new OrderItem(m.getId(), m.getName(), m.getPrice(), item.quantity());
        }).toList();
    }

    private Order replay(Order order, String hash) {
        if (!order.getRequestHash().equals(hash)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_KEY_REUSED",
                    "This Idempotency-Key was already used with a different request");
        }
        return order;
    }

    private void requireParticipant(Order order, AuthUser user) {
        boolean allowed = switch (user.role()) {
            case ADMIN -> true;
            case CUSTOMER -> user.id().equals(order.getCustomerId());
            case RESTAURANT -> user.id().equals(order.getRestaurantId());
            case RIDER -> user.id().equals(order.getRiderId());
        };
        if (!allowed) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "This is not your order");
        }
    }

    private void requireRoleFor(OrderStatus next, AuthUser user) {
        User.Role role = user.role();
        boolean allowed = role == User.Role.ADMIN || switch (next) {
            case ACCEPTED, READY -> role == User.Role.RESTAURANT;
            case PICKED_UP, DELIVERED -> role == User.Role.RIDER;
            case CANCELLED -> role == User.Role.CUSTOMER || role == User.Role.RESTAURANT;
            case PLACED -> true; // never a legal target, so it fails as INVALID_TRANSITION
        };
        if (!allowed) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "A " + role + " cannot set an order to " + next);
        }
    }

    private ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found");
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}