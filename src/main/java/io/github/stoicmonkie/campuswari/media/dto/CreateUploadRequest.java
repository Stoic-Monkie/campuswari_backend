package io.github.stoicmonkie.campuswari.media.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** Asks for an upload slot. {@code purpose} is POST_IMAGE or AVATAR; {@code contentType} image/jpeg or image/png. */
public record CreateUploadRequest(
        @NotBlank String purpose,
        @NotBlank String contentType,
        @NotNull @Positive Long size) {
}
