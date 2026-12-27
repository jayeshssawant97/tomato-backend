package com.tomato.backend.controller;

import com.tomato.backend.dto.Location;
import com.tomato.backend.entity.MenuItem;
import com.tomato.backend.entity.Restaurant;
import com.tomato.backend.exception.ApiException;
import com.tomato.backend.repository.MenuItemRepository;
import com.tomato.backend.repository.RestaurantRepository;
import com.tomato.backend.security.AuthUser;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/restaurants")
public class RestaurantController {

    private final RestaurantRepository restaurants;
    private final MenuItemRepository menuItems;

    public RestaurantController(RestaurantRepository restaurants, MenuItemRepository menuItems) {
        this.restaurants = restaurants;
        this.menuItems = menuItems;
    }

    public record ProfileRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull @Valid Location location) {}

    public record MenuItemRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull @DecimalMin("0.01") @Digits(integer = 6, fraction = 2) BigDecimal price) {}

    public record MenuItemResponse(UUID id, String name, BigDecimal price) {
        static MenuItemResponse from(MenuItem m) {
            return new MenuItemResponse(m.getId(), m.getName(), m.getPrice());
        }
    }

    // Create or update my restaurant
    @Operation(summary = "Restaurant: create or update my restaurant")
    @PutMapping("/me")
    @PreAuthorize("hasRole('RESTAURANT')")
    public Restaurant saveProfile(@AuthenticationPrincipal AuthUser user,
                                  @Valid @RequestBody ProfileRequest request) {
        return restaurants.save(new Restaurant(user.id(), request.name().trim(),
                request.location().lat(), request.location().lng()));
    }

    @Operation(summary = "Restaurant: add a menu item")
    @PostMapping("/me/menu")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('RESTAURANT')")
    public MenuItemResponse addMenuItem(@AuthenticationPrincipal AuthUser user,
                                        @Valid @RequestBody MenuItemRequest request) {
        requireRestaurant(user.id());
        return MenuItemResponse.from(menuItems.save(
                new MenuItem(user.id(), request.name().trim(), request.price())));
    }

    @Operation(summary = "Any user: a restaurant's menu")
    @GetMapping("/{id}/menu")
    public List<MenuItemResponse> menu(@PathVariable UUID id) {
        requireRestaurant(id);
        return menuItems.findByRestaurantIdOrderByName(id).stream()
                .map(MenuItemResponse::from).toList();
    }

    private void requireRestaurant(UUID id) {
        if (!restaurants.existsById(id)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "Restaurant not found");
        }
    }
}
