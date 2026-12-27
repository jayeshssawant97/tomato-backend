package com.tomato.backend.service;

import com.tomato.backend.dto.Location;
import com.tomato.backend.entity.MenuItem;
import com.tomato.backend.entity.Restaurant;
import com.tomato.backend.entity.User;
import com.tomato.backend.repository.MenuItemRepository;
import com.tomato.backend.repository.RestaurantRepository;
import com.tomato.backend.repository.RiderLoadRepository;
import com.tomato.backend.repository.UserRepository;
import com.tomato.backend.security.JwtService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

// Creates ready-to-use test accounts for the challenge's automatic tests
@Service
@ConditionalOnProperty("app.eval.enabled")
public class EvalService {

    private final UserRepository users;
    private final RestaurantRepository restaurants;
    private final MenuItemRepository menuItems;
    private final RiderLoadRepository loads;
    private final JwtService jwtService;

    public EvalService(UserRepository users, RestaurantRepository restaurants, MenuItemRepository menuItems,
                       RiderLoadRepository loads, JwtService jwtService) {
        this.users = users;
        this.restaurants = restaurants;
        this.menuItems = menuItems;
        this.loads = loads;
        this.jwtService = jwtService;
    }

    @Transactional
    public List<User> createRiders(int count, int capacity) {
        List<User> riders = createUsers(User.Role.RIDER, count);
        riders.forEach(r -> loads.create(r.getId(), capacity));
        return riders;
    }

    @Transactional
    public List<User> createRestaurants(int count, Location near) {
        List<User> accounts = createUsers(User.Role.RESTAURANT, count);
        for (User account : accounts) {
            restaurants.save(new Restaurant(account.getId(), account.getName(), near.lat(), near.lng()));
            menuItems.saveAll(List.of(
                    new MenuItem(account.getId(), "Margherita Pizza", new BigDecimal("249.00")),
                    new MenuItem(account.getId(), "Veg Burger", new BigDecimal("129.00")),
                    new MenuItem(account.getId(), "Tomato Soup", new BigDecimal("99.00"))));
        }
        return accounts;
    }

    @Transactional
    public List<User> createCustomers(int count) {
        return createUsers(User.Role.CUSTOMER, count);
    }

    public String token(User user) {
        return jwtService.generateToken(user);
    }

    private List<User> createUsers(User.Role role, int count) {
        List<User> created = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            User user = new User();
            user.setName("Eval " + role.name().toLowerCase() + " " + i);
            user.setEmail("eval-" + UUID.randomUUID() + "@eval.test");
            user.setPassword("no-password-login"); // not a valid hash, so only the token works
            user.setRole(role);
            created.add(user);
        }
        return users.saveAllAndFlush(created);
    }
}
