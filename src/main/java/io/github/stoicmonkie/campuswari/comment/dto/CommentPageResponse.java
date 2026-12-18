package io.github.stoicmonkie.campuswari.comment.dto;

import java.util.List;

/**
 * One page, <b>oldest first</b> (a conversation reads top to bottom). {@code nextCursor} is opaque:
 * pass it back as {@code ?cursor=}. It is {@code null} on the last page. A comment written while a
 * reader is paging appears on a later page, at the end, which is where it belongs.
 */
public record CommentPageResponse(List<CommentResponse> items, String nextCursor) {
}
