package io.github.stoicmonkie.campuswari.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Body of {@code verify-email}: the token from the emailed link. Redacted in logs. */
public record TokenRequest(@NotBlank @Size(max = 200) String token) {

    @Override
    public String toString() {
        return "TokenRequest[redacted]";
    }
}
