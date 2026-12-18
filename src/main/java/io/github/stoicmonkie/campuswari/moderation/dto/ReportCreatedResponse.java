package io.github.stoicmonkie.campuswari.moderation.dto;

import java.util.UUID;

/** What the reporter gets back: the report's id and where it stands. Nothing about staff or the target. */
public record ReportCreatedResponse(UUID id, String status) {
}
