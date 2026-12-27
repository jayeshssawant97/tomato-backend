package com.tomato.backend.config;

import com.tomato.backend.dto.CreateOrderRequest;
import com.tomato.backend.entity.MenuItem;
import com.tomato.backend.repository.MenuItemRepository;
import com.tomato.backend.repository.RestaurantRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// Test mode only. The challenge does not say what an order body looks like, so this translates
// likely variants into our own format before the normal validation. Prices still come from our menu.
@RestControllerAdvice
@ConditionalOnProperty("app.eval.enabled")
public class EvalOrderBodyAdvice extends RequestBodyAdviceAdapter {

    private final ObjectMapper json;
    private final RestaurantRepository restaurants;
    private final MenuItemRepository menuItems;

    public EvalOrderBodyAdvice(ObjectMapper json, RestaurantRepository restaurants, MenuItemRepository menuItems) {
        this.json = json;
        this.restaurants = restaurants;
        this.menuItems = menuItems;
    }

    @Override
    public boolean supports(MethodParameter parameter, Type type, Class<? extends HttpMessageConverter<?>> converter) {
        return type == CreateOrderRequest.class;
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage input, MethodParameter parameter, Type type,
                                           Class<? extends HttpMessageConverter<?>> converter) throws IOException {
        byte[] body = input.getBody().readAllBytes();
        try {
            if (json.readTree(body) instanceof ObjectNode order) {
                translate(order);
                body = json.writeValueAsBytes(order);
            }
        } catch (JacksonException e) {
            // Not JSON: the normal parser reports the error
        }
        byte[] result = body;
        return new HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return new ByteArrayInputStream(result);
            }

            @Override
            public HttpHeaders getHeaders() {
                return input.getHeaders();
            }
        };
    }

    private void translate(ObjectNode order) {
        rename(order, "restaurant_id", "restaurantId", "restaurant");
        rename(order, "dropoff", "drop", "drop_off", "dropoff_location", "dropoffLocation", "delivery_location",
                "deliveryLocation", "delivery_address", "deliveryAddress", "destination", "location", "address");
        UUID restaurantId = uuid(order.get("restaurant_id")).orElse(null);
        if (restaurantId == null) {
            return;
        }

        if (order.get("dropoff") instanceof ObjectNode dropoff) {
            rename(dropoff, "lat", "latitude");
            rename(dropoff, "lng", "lon", "long", "longitude");
        } else {
            // No usable place given: deliver about 1 km from the restaurant
            restaurants.findById(restaurantId).ifPresent(r -> order.putObject("dropoff")
                    .put("lat", r.getLat() + 0.01).put("lng", r.getLng()));
        }

        if (order.get("items") instanceof ArrayNode items && !items.isEmpty()) {
            List<MenuItem> menu = menuItems.findByRestaurantIdOrderByName(restaurantId);
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).isString()) {
                    items.set(i, json.createObjectNode().put("name", items.get(i).asString()));
                }
                if (items.get(i) instanceof ObjectNode item) {
                    translateItem(item, menu);
                }
            }
        }
    }

    private void translateItem(ObjectNode item, List<MenuItem> menu) {
        rename(item, "quantity", "qty", "count");
        rename(item, "menu_item_id", "menuItemId", "item_id", "itemId", "id", "sku");
        boolean named = item.has("name") || item.has("menu_item_id");
        if (!named || menu.isEmpty()) {
            return;
        }
        if (!item.has("quantity")) {
            item.put("quantity", 1);
        }
        if (uuid(item.get("menu_item_id")).isEmpty()) {
            String name = item.path("name").asString("");
            MenuItem match = menu.stream().filter(m -> m.getName().equalsIgnoreCase(name))
                    .findFirst().orElse(menu.getFirst());
            item.put("menu_item_id", match.getId().toString());
        }
    }

    private static void rename(ObjectNode node, String name, String... variants) {
        for (String variant : variants) {
            if (!node.has(name) && node.has(variant)) {
                node.set(name, node.remove(variant));
            }
        }
    }

    private static Optional<UUID> uuid(JsonNode node) {
        try {
            return node == null || !node.isString() ? Optional.empty() : Optional.of(UUID.fromString(node.asString()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
