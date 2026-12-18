package io.github.stoicmonkie.campuswari.comment;

import io.github.stoicmonkie.campuswari.abuse.RateLimits;
import io.github.stoicmonkie.campuswari.abuse.RateRule;
import io.github.stoicmonkie.campuswari.audit.AuditEvent;
import io.github.stoicmonkie.campuswari.audit.AuditService;
import io.github.stoicmonkie.campuswari.auth.ClientInfo;
import io.github.stoicmonkie.campuswari.comment.dto.CommentPageResponse;
import io.github.stoicmonkie.campuswari.comment.dto.CommentResponse;
import io.github.stoicmonkie.campuswari.comment.dto.CreateCommentRequest;
import io.github.stoicmonkie.campuswari.common.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/**
 * Every endpoint requires a valid access token (see {@code SecurityConfig}: {@code anyRequest().authenticated()}).
 * The caller's id always comes from the token. The per-account limit on creating comments runs here,
 * keyed by the caller's id, because the per-address filter only covers {@code /api/auth}.
 *
 * <p>There is no {@code Location} header on create: comments have no endpoint of their own to point to.
 */
@RestController
public class CommentController {

    private final CommentService comments;
    private final RateLimits limits;
    private final AuditService audit;

    public CommentController(CommentService comments, RateLimits limits, AuditService audit) {
        this.comments = comments;
        this.limits = limits;
        this.audit = audit;
    }

    @PostMapping("/api/posts/{postId}/comments")
    public ResponseEntity<CommentResponse> create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId,
                                                  @Valid @RequestBody CreateCommentRequest request,
                                                  HttpServletRequest http) {
        UUID userId = CurrentUser.id(jwt);
        limits.enforce(RateRule.COMMENT_CREATE_USER, "u:" + userId, ClientInfo.from(http));
        return ResponseEntity.status(HttpStatus.CREATED).body(comments.create(userId, postId, request.content()));
    }

    @GetMapping("/api/posts/{postId}/comments")
    public CommentPageResponse list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId,
                                    @RequestParam(required = false) String cursor,
                                    @RequestParam(required = false) Integer limit) {
        return comments.list(CurrentUser.id(jwt), postId, cursor, limit);
    }

    @DeleteMapping("/api/comments/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                       HttpServletRequest http) {
        CommentService.Deletion deletion = comments.delete(CurrentUser.id(jwt), id);
        if (deletion.byModerator()) {
            // After the service's transaction has committed: moderators acting on other people's
            // content always leave a trace, and a failed audit write cannot undo the delete.
            audit.record(AuditEvent.COMMENT_DELETED_BY_MODERATOR, deletion.deletedBy(), ClientInfo.from(http),
                    Map.of("commentId", deletion.commentId().toString(),
                            "postId", deletion.postId().toString(),
                            "authorId", deletion.authorId().toString()));
        }
        return ResponseEntity.noContent().build();
    }
}
