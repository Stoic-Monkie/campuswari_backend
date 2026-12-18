package io.github.stoicmonkie.campuswari.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Body of {@code reset-password}. The password has only {@code @NotNull}; see {@link RegisterRequest}. */
public record ResetPasswordRequest(
        @NotBlank @Size(max = 200) String token,
        @NotNull String password) {

    @Override
    public String toString() {
        return "ResetPasswordRequest[redacted]";
    }
}
