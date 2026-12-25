package com.tomato.backend.service;

import com.tomato.backend.dto.PaymentWebhookEvent;
import com.tomato.backend.entity.Order;
import com.tomato.backend.entity.OrderStatus;
import com.tomato.backend.entity.PaymentStatus;
import com.tomato.backend.exception.ApiException;
import com.tomato.backend.repository.OrderRepository;
import com.tomato.backend.repository.PaymentEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    public enum Result { PROCESSED, DUPLICATE, IGNORED }

    private final PaymentEventRepository events;
    private final OrderRepository orders;

    public PaymentService(PaymentEventRepository events, OrderRepository orders) {
        this.events = events;
        this.orders = orders;
    }

    // Event row and order change commit together. If anything fails, both roll back
    // and the provider can safely send the event again.
    @Transactional
    public Result handle(PaymentWebhookEvent event) {
        if (event == null || event.id() == null || event.id().isBlank()
                || event.id().length() > 255 || event.type() == null) {
            throw invalid("Event needs an id and a type");
        }
        if (!event.type().equals("payment.succeeded")) {
            return Result.IGNORED;
        }
        PaymentWebhookEvent.Data data = event.data();
        if (data == null || data.orderId() == null || data.amount() == null) {
            throw invalid("Event data needs an order_id and an amount");
        }

        Order order = orders.findForUpdate(data.orderId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));

        // compareTo, not equals: 499 and 499.00 are the same amount
        if (data.amount().compareTo(order.getTotal()) != 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "AMOUNT_MISMATCH",
                    "Paid amount does not match the order total");
        }
        if (events.insertIfNew(event.id(), order.getId(), data.amount(), Instant.now()) == 0) {
            return Result.DUPLICATE;
        }

        if (order.getPaymentStatus() != PaymentStatus.PENDING) {
            log.warn("Order {} already {}; extra payment event {}",
                    order.getId(), order.getPaymentStatus(), event.id());
        } else if (order.getStatus() == OrderStatus.CANCELLED) {
            // Customer cancelled before the payment arrived: give the money back
            order.setPaymentStatus(PaymentStatus.REFUNDED);
        } else {
            order.setPaymentStatus(PaymentStatus.PAID);
            order.moveTo(OrderStatus.ACCEPTED);
        }
        return Result.PROCESSED;
    }

    private ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EVENT", message);
    }
}