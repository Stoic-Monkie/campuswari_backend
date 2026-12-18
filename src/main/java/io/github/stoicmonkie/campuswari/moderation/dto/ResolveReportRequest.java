package io.github.stoicmonkie.campuswari.moderation.dto;

import jakarta.validation.constraints.NotBlank;

/** {@code resolution} is ACTIONED or DISMISSED. */
public record ResolveReportRequest(@NotBlank String resolution) {
}
