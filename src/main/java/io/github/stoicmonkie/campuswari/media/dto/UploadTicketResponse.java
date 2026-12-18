package io.github.stoicmonkie.campuswari.media.dto;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Where and how to upload. Send the file with {@code method} to {@code uploadUrl} with exactly these headers. */
public record UploadTicketResponse(UUID uploadId, String method, String uploadUrl, Map<String, String> headers,
                                   Instant expiresAt) {
}
