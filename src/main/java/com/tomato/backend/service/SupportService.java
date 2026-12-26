package com.tomato.backend.service;

import com.tomato.backend.dto.OrderReport;
import com.tomato.backend.dto.SupportAnswer;
import com.tomato.backend.entity.OrderStatus;
import com.tomato.backend.entity.PaymentStatus;
import com.tomato.backend.security.AuthUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Asks Claude first. If it is switched off, down, or gives an answer that does not match the data,
// fixed sentences built from the same tools answer instead, so support always works.
@Service
public class SupportService {

    private static final Logger log = LoggerFactory.getLogger(SupportService.class);
    private static final Pattern ORDER_ID = Pattern.compile(
            "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", Pattern.CASE_INSENSITIVE);
    private static final Pattern ASKS_WHY = Pattern.compile(
            "\\b(why|late|delay\\w*|slow|taking|long)\\b", Pattern.CASE_INSENSITIVE);

    private final SupportTools tools;
    private final OrderService orderService;
    private final ClaudeSupport claude; // null when AI is switched off

    public SupportService(SupportTools tools, OrderService orderService, ObjectProvider<ClaudeSupport> claude) {
        this.tools = tools;
        this.orderService = orderService;
        this.claude = claude.getIfAvailable();
    }

    public SupportAnswer ask(String question, UUID orderId, AuthUser user) {
        if (orderId != null) {
            orderService.get(orderId, user); // 404 or 403 if this user may not see the order
        }
        if (claude != null) {
            try {
                return claude.ask(question, orderId, user);
            } catch (RuntimeException e) {
                log.warn("AI support failed, answering with rules: {}", e.toString());
            }
        }
        return answerWithRules(question, orderId, user);
    }

    private SupportAnswer answerWithRules(String question, UUID orderId, AuthUser user) {
        List<String> used = new ArrayList<>();
        UUID target = orderId;
        Matcher inQuestion = ORDER_ID.matcher(question);
        if (target == null && inQuestion.find()) {
            target = UUID.fromString(inQuestion.group());
        }
        if (target == null) {
            used.add(SupportTools.LIST_ORDERS);
            target = newest(tools.listRecentOrders(user)).orElse(null);
            if (target == null) {
                return rules("I can't find any orders on your account. If you have an order ID, please send it.",
                        null, used);
            }
        }
        used.add(SupportTools.GET_ORDER);
        OrderReport report = tools.getOrder(target, user).orElse(null);
        if (report == null) {
            return rules("I can't find that order on your account. Please check the order ID.", null, used);
        }
        return rules(describe(report, ASKS_WHY.matcher(question).find()), report, used);
    }

    private Optional<UUID> newest(List<SupportTools.RecentOrder> recent) {
        return recent.stream()
                .filter(o -> o.status() != OrderStatus.DELIVERED && o.status() != OrderStatus.CANCELLED)
                .findFirst().or(() -> recent.stream().findFirst())
                .map(SupportTools.RecentOrder::orderId);
    }

    private String describe(OrderReport r, boolean asksWhy) {
        List<String> parts = new ArrayList<>();
        parts.add(switch (r.status()) {
            case PLACED -> "The order is placed and waiting for the payment to be confirmed.";
            case ACCEPTED -> "The restaurant has accepted the order and is preparing it.";
            case READY -> r.riderId() == null
                    ? "The food is ready and we are looking for a rider."
                    : "The food is ready and a rider is on the way to the restaurant.";
            case PICKED_UP -> "The rider has picked up the order and is on the way.";
            case DELIVERED -> "The order has been delivered.";
            case CANCELLED -> r.paymentStatus() == PaymentStatus.REFUNDED
                    ? "The order was cancelled and the payment was refunded." : "The order was cancelled.";
        });
        if (r.etaMinutes() != null) {
            parts.add("It should arrive in about " + r.etaMinutes() + " minutes.");
        }
        if (r.status() == OrderStatus.CANCELLED) {
            return String.join(" ", parts);
        }
        if (r.late()) {
            parts.add((r.status() == OrderStatus.DELIVERED ? "It arrived about " : "It is running about ")
                    + r.minutesLate() + " minutes late.");
        } else if (asksWhy) {
            parts.add(r.status() == OrderStatus.DELIVERED ? "It arrived on time." : "It is not running late so far.");
        }
        if ((r.late() || asksWhy) && !r.delays().isEmpty()) {
            parts.add(r.delays().getFirst().explanation());
        }
        return String.join(" ", parts);
    }

    private SupportAnswer rules(String answer, OrderReport report, List<String> used) {
        return SupportAnswer.of(answer, report, used, SupportAnswer.Source.RULES);
    }
}
