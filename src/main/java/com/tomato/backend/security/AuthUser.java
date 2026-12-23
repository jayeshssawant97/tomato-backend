package com.tomato.backend.security;

import com.tomato.backend.entity.User;

import java.util.UUID;

public record AuthUser(UUID id, String email, User.Role role) {}
