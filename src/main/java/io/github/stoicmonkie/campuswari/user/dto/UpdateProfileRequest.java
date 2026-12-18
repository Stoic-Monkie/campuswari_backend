package io.github.stoicmonkie.campuswari.user.dto;

import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * {@code PATCH /api/users/me}. Only these fields can be changed here (display name, bio, and a new avatar via
 * {@code avatarUploadId}: a READY upload of purpose AVATAR that the caller owns): there is deliberately no
 * {@code role}, {@code status}, {@code email} or {@code username}, and unknown JSON fields are
 * rejected, so a client cannot "slip in" extra properties (mass assignment).
 *
 * <p>Semantics: a missing or {@code null} field is left unchanged. To clear the bio, send
 * {@code ""}. The sizes here are only a coarse guard against huge payloads; the exact limits
 * (60 and 300 characters, counted after cleaning) are enforced in {@code UserService}.
 */
public record UpdateProfileRequest(
        @Size(max = 200) String displayName,
        @Size(max = 1000) String bio,
        UUID avatarUploadId) {

    /** Display name and bio only. */
    public UpdateProfileRequest(String displayName, String bio) {
        this(displayName, bio, null);
    }
}
