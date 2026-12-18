package io.github.stoicmonkie.campuswari.moderation.dto;

import java.util.List;

/** {@code nextCursor} is null on the last page. */
public record StaffPostPageResponse(List<StaffPostResponse> items, String nextCursor) {
}
