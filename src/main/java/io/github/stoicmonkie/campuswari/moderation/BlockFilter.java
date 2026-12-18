package io.github.stoicmonkie.campuswari.moderation;

/**
 * The one SQL fragment that applies blocks, shared by the post and comment queries so the rule is
 * written (and tested) once.
 *
 * <p>Blocks hide <b>both ways</b>: if A blocked B, then A cannot see B's content and B cannot see A's.
 * The fragment is two {@code NOT EXISTS} lookups, one per direction. Each one names both columns of the
 * {@code user_blocks} primary key {@code (blocker_id, blocked_id)}, so each is a single index lookup per
 * row, not a scan.
 *
 * <p>Injection safety: the fragment is built only from the two fixed strings the caller passes (a column
 * name and a parameter name written in the repository's own source). No request data is ever
 * concatenated; the viewer's id is bound as a named parameter like every other value.
 */
public final class BlockFilter {

    private BlockFilter() {
    }

    /**
     * @param authorColumn the author's id column in the calling query, e.g. {@code "p.author_id"}
     * @param viewerParam  the named parameter holding the viewer's id, e.g. {@code ":viewerId"}
     * @return a condition that is true when neither user has blocked the other
     */
    public static String between(String authorColumn, String viewerParam) {
        return "NOT EXISTS (SELECT 1 FROM user_blocks b1 WHERE b1.blocker_id = " + viewerParam
                + " AND b1.blocked_id = " + authorColumn + ")"
                + " AND NOT EXISTS (SELECT 1 FROM user_blocks b2 WHERE b2.blocker_id = " + authorColumn
                + " AND b2.blocked_id = " + viewerParam + ")";
    }
}
