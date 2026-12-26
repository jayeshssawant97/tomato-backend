package com.tomato.backend.service;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.*;
import com.tomato.backend.dto.OrderReport;
import com.tomato.backend.dto.SupportAnswer;
import com.tomato.backend.entity.OrderStatus;
import com.tomato.backend.security.AuthUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

// Lets Claude answer in natural language. Claude knows nothing about orders by itself:
// it must call our tools, and an answer that does not match the real status is thrown away.
@Service
@ConditionalOnProperty("app.support.ai-enabled")
public class ClaudeSupport {

    private static final int MAX_TURNS = 5;
    private static final Duration MAX_TIME = Duration.ofSeconds(20);

    private static final String INSTRUCTIONS = """
            You are the support assistant of Tomato, a food delivery service. You answer questions about
            orders, for example "where is my order?" or "why is it late?".

            Facts about orders come only from your tools. Before you talk about an order, call get_order for it
            in this conversation. If the user did not say which order they mean, call list_recent_orders and
            choose the newest one that is not DELIVERED or CANCELLED, or else the newest one. If a tool finds
            nothing, say so.

            State only what the tool results say. Do not guess reasons, times or promises that are not there.
            If the user asks why an order is late, use "late", "minutes_late" and "delays" from get_order. If
            "late" is false, say it is on schedule, and mention what "delays" shows, if anything.
            You can't change, cancel or refund orders. Politely turn down anything that is not about Tomato orders.

            Reply in the user's language, in one to three short, friendly sentences of plain text. Say statuses
            in everyday words, such as "on its way to you", and give times as "in about 12 minutes".

            In the output, order_id and status are those of the order you talk about, copied from get_order.
            Set both to null if the answer is not about one particular order.
            """;

    private final AnthropicClient client;
    private final SupportTools tools;
    private final ObjectMapper json;
    private final String model;

    public ClaudeSupport(SupportTools tools, ObjectMapper json, @Value("${app.support.model}") String model) {
        // Reads ANTHROPIC_API_KEY, or the sign-in made with "ant auth login"
        this.client = AnthropicOkHttpClient.builder().fromEnv()
                .timeout(Duration.ofSeconds(15)).maxRetries(1).build();
        this.tools = tools;
        this.json = json;
        this.model = model;
    }

    private record Reply(String answer, String orderId, OrderStatus status) {}

    // Throws if there is no trustworthy answer. SupportService then answers without AI.
    public SupportAnswer ask(String question, UUID orderId, AuthUser user) {
        String message = "The user is a " + user.role() + ".\n"
                + (orderId == null ? "" : "They ask about order " + orderId + ".\n")
                + "Question: " + question;

        MessageCreateParams.Builder request = MessageCreateParams.builder()
                .model(model)
                .maxTokens(4000L)
                .system(INSTRUCTIONS)
                .addTool(tool(SupportTools.LIST_ORDERS, "Lists the user's 5 most recent orders, newest first.",
                        Map.of()))
                .addTool(tool(SupportTools.GET_ORDER,
                        "Gets the current state of one of the user's orders: status, arrival estimate, "
                                + "whether it is late, and the measured reasons for any delay.",
                        Map.of("order_id", Map.of("type", "string", "description", "The order's UUID"))))
                .outputConfig(BetaOutputConfig.builder()
                        .effort(BetaOutputConfig.Effort.LOW)
                        .format(replyFormat()).build())
                // If the model declines a harmless question, another Claude model answers it
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .fallbacksDefault()
                .addUserMessage(message);

        Instant deadline = Instant.now().plus(MAX_TIME);
        Map<UUID, OrderReport> seen = new HashMap<>();
        List<String> used = new ArrayList<>();

        for (int turn = 0; turn < MAX_TURNS && Instant.now().isBefore(deadline); turn++) {
            BetaMessage response = client.beta().messages().create(request.build());
            BetaStopReason stop = response.stopReason().orElse(null);

            if (BetaStopReason.END_TURN.equals(stop)) {
                return check(response, orderId, seen, used);
            }
            if (!BetaStopReason.TOOL_USE.equals(stop)) {
                throw new IllegalStateException("Claude stopped with " + stop);
            }
            request.addMessage(response);
            request.addUserMessageOfContentBlockParams(response.content().stream()
                    .flatMap(block -> block.toolUse().stream())
                    .map(call -> BetaContentBlockParam.ofToolResult(BetaToolResultBlockParam.builder()
                            .toolUseId(call.id())
                            .content(run(call, user, seen, used))
                            .build()))
                    .toList());
        }
        throw new IllegalStateException("Claude needed too long");
    }

    private String run(BetaToolUseBlock call, AuthUser user, Map<UUID, OrderReport> seen, List<String> used) {
        used.add(call.name());
        if (call.name().equals(SupportTools.LIST_ORDERS)) {
            return json.writeValueAsString(tools.listRecentOrders(user));
        }
        if (call.name().equals(SupportTools.GET_ORDER)) {
            Object id = call._input().convert(Map.class).get("order_id");
            Optional<OrderReport> report = parseId(String.valueOf(id)).flatMap(o -> tools.getOrder(o, user));
            report.ifPresent(r -> seen.put(r.orderId(), r));
            return report.map(json::writeValueAsString).orElse("No order with this id belongs to the user.");
        }
        return "There is no such tool.";
    }

    // The answer must be about an order that was really looked up, with its real status
    private SupportAnswer check(BetaMessage response, UUID askedFor, Map<UUID, OrderReport> seen, List<String> used) {
        String text = response.content().stream().flatMap(block -> block.text().stream())
                .reduce((earlier, last) -> last).orElseThrow().text();
        Reply reply = json.readValue(text, Reply.class);

        if (reply.answer() == null || reply.answer().isBlank()) {
            throw new IllegalStateException("Claude gave no answer");
        }
        if (reply.orderId() == null) {
            if (reply.status() != null) {
                throw new IllegalStateException("Claude named a status without an order");
            }
            return SupportAnswer.of(reply.answer(), null, used, SupportAnswer.Source.AI);
        }
        OrderReport report = parseId(reply.orderId()).map(seen::get).orElse(null);
        if (report == null || report.status() != reply.status()
                || (askedFor != null && !askedFor.equals(report.orderId()))) {
            throw new IllegalStateException("Claude's answer does not match the order data");
        }
        return SupportAnswer.of(reply.answer(), report, used, SupportAnswer.Source.AI);
    }

    private static Optional<UUID> parseId(String text) {
        try {
            return Optional.of(UUID.fromString(text));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static BetaTool tool(String name, String description, Map<String, Object> properties) {
        return BetaTool.builder().name(name).description(description)
                .inputSchema(BetaTool.InputSchema.builder()
                        .properties(JsonValue.from(properties))
                        .required(List.copyOf(properties.keySet()))
                        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                        .build())
                .strict(true)
                .build();
    }

    private static BetaJsonOutputFormat replyFormat() {
        List<String> statuses = Arrays.stream(OrderStatus.values()).map(Enum::name).toList();
        return BetaJsonOutputFormat.builder().schema(BetaJsonOutputFormat.Schema.builder()
                .putAdditionalProperty("type", JsonValue.from("object"))
                .putAdditionalProperty("properties", JsonValue.from(Map.of(
                        "answer", Map.of("type", "string"),
                        "order_id", Map.of("anyOf", List.of(Map.of("type", "string"), Map.of("type", "null"))),
                        "status", Map.of("anyOf", List.of(
                                Map.of("type", "string", "enum", statuses), Map.of("type", "null"))))))
                .putAdditionalProperty("required", JsonValue.from(List.of("answer", "order_id", "status")))
                .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                .build()).build();
    }
}
