package com.wallet.user.dto;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * DTOs decouple the API contract from JPA entities:
 * we never leak password hashes, versions, or lazy proxies to clients.
 */
public final class UserDtos {

    private UserDtos() {}

    public record UserResponse(
            UUID id,
            String email,
            String fullName,
            boolean emailVerified,
            Set<String> roles,
            Instant createdAt
    ) {}
}
