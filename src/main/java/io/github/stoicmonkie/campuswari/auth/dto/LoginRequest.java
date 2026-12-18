package io.github.stoicmonkie.campuswari.auth.dto;

import io.github.stoicmonkie.campuswari.auth.TokenDelivery;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * {@code POST /api/auth/login}. See {@link RegisterRequest} for why the password has no size
 * constraint. {@code delivery} is optional and defaults to {@code BODY}.
 */
public record LoginRequest(
        @NotBlank @Size(max = 254) String email,
        @NotNull String password,
        TokenDelivery delivery) {

    public TokenDelivery deliveryOrDefault() {
        return delivery == null ? TokenDelivery.BODY : delivery;
    }

    @Override
    public String toString() {
        return "LoginRequest[redacted]";
    }
}
