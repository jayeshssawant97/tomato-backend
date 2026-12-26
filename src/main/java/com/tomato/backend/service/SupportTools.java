package com.tomato.backend.service;

import com.tomato.backend.dto.OrderReport;
import com.tomato.backend.entity.Order;
import com.tomato.backend.entity.OrderStatus;
import com.tomato.backend.exception.ApiException;
import com.tomato.backend.repository.OrderRepository;
import com.tomato.backend.security.AuthUser;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// The only way support can see data. Both tools are tied to the logged-in user, so no
// question, however cleverly worded, can reveal someone else's order.
@Service
public class SupportTools {

    public static final String LIST_ORDERS = "list_recent_orders";
    public static final String GET_ORDER = "get_order";

    private final OrderRepository orders;
    private final OrderService orderService;
    private final OrderReportService reports;

    public SupportTools(OrderRepository orders, OrderService orderService, OrderReportService reports) {
        this.orders = orders;
        this.orderService = orderService;
        this.reports = reports;
    }

    public record RecentOrder(UUID orderId, OrderStatus status, Instant placedAt,
                              BigDecimal total, List<String> items) {}

    public List<RecentOrder> listRecentOrders(AuthUser user) {
        return orders.findRecentOf(user.id(), Limit.of(5)).stream().map(this::summary).toList();
    }

    // Empty if the order does not exist or belongs to someone else: the caller cannot tell which
    public Optional<OrderReport> getOrder(UUID orderId, AuthUser user) {
        try {
            return Optional.of(reports.report(orderService.get(orderId, user)));
        } catch (ApiException e) {
            return Optional.empty();
        }
    }

    private RecentOrder summary(Order o) {
        return new RecentOrder(o.getId(), o.getStatus(), o.getPlacedAt(), o.getTotal(),
                o.getItems().stream().map(i -> i.quantity() + " x " + i.name()).toList());
    }
}
