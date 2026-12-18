package io.github.stoicmonkie.campuswari.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Body of {@code resend-verification} and {@code forgot-password}. */
public record EmailRequest(@NotBlank @Size(max = 254) String email) {
}
