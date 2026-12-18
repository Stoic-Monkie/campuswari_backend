package io.github.stoicmonkie.campuswari.post.dto;

import java.util.List;

/**
 * One page, newest first. {@code nextCursor} is opaque: pass it back as {@code ?cursor=} to get the
 * next page. It is {@code null} on the last page.
 */
public record PostPageResponse(List<PostResponse> items, String nextCursor) {
}
