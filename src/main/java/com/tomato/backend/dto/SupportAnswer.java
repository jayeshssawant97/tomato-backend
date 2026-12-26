package com.tomato.backend.dto;

import com.tomato.backend.entity.OrderStatus;

import java.util.List;
import java.util.UUID;

// answer is for people. The other fields come straight from the database, never from the AI.
public record SupportAnswer(String answer, UUID orderId, OrderStatus status, Integer etaMinutes,
                            Boolean late, DelayReason delayReason, List<String> toolsUsed, Source source) {

    public enum Source { AI, RULES }

    public static SupportAnswer of(String answer, OrderReport report, List<String> toolsUsed, Source source) {
        if (report == null) {
            return new SupportAnswer(answer, null, null, null, null, null, toolsUsed, source);
        }
        return new SupportAnswer(answer, report.orderId(), report.status(), report.etaMinutes(), report.late(),
                report.delays().isEmpty() ? null : report.delays().getFirst().reason(), toolsUsed, source);
    }
}
