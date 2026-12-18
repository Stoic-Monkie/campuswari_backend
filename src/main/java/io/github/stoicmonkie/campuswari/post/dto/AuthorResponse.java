package io.github.stoicmonkie.campuswari.post.dto;

import java.util.UUID;

/** The public part of a post's author. No email, role or status. */
public record AuthorResponse(UUID id, String username, String displayName, String avatarUrl) {
}
