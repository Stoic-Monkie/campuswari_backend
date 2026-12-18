package io.github.stoicmonkie.campuswari.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * {@code POST /api/auth/register}.
 *
 * <p>{@code password} deliberately has only {@code @NotNull}. If a size constraint failed, Spring's
 * validation exception message would contain the rejected value, i.e. the password, and that text
 * can end up in debug logs. Length rules for passwords are enforced in {@code PasswordPolicy}, which
 * never echoes the value. {@code toString} is redacted for the same reason.
 */
public record RegisterRequest(
        @NotBlank @Size(max = 254) String email,
        @NotBlank @Size(max = 60) String username,
        @NotBlank @Size(max = 200) String displayName,
        @NotNull String password) {

    @Override
    public String toString() {
        return "RegisterRequest[redacted]";
    }
}
