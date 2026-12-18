package io.github.stoicmonkie.campuswari.media.dto;

import java.util.UUID;

/** The state of an upload. {@code url}, {@code width} and {@code height} are set once it is READY. */
public record UploadResponse(UUID id, String status, String purpose, String url, Integer width, Integer height) {
}
