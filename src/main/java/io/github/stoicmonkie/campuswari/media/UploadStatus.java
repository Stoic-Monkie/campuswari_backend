package io.github.stoicmonkie.campuswari.media;

/**
 * Mirrors the {@code uploads_status_valid} CHECK constraint. PENDING (slot issued) to READY (validated and
 * re-encoded) to ATTACHED (claimed by a post or avatar, once). REJECTED is final.
 */
public enum UploadStatus {
    PENDING,
    READY,
    ATTACHED,
    REJECTED
}
