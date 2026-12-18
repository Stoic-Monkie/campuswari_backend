package io.github.stoicmonkie.campuswari.moderation.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * What a student may send. Nothing else is accepted (unknown fields are rejected), so a client cannot set
 * a status, a reporter or a resolution. {@code targetType} is POST, COMMENT or USER; {@code reason} is one of
 * SPAM, HARASSMENT, HATE, NSFW, IMPERSONATION, OTHER; the service checks both. The {@code @Size} is only a
 * coarse guard against huge bodies: the real limit (500 characters) is enforced in the service.
 */
public record CreateReportRequest(
        @NotBlank String targetType,
        @NotNull UUID targetId,
        @NotBlank String reason,
        @Size(max = 2000) String details) {
}
