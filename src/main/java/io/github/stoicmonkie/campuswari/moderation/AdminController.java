package io.github.stoicmonkie.campuswari.moderation;

import io.github.stoicmonkie.campuswari.moderation.dto.ReportPageResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.ResolveReportRequest;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffCommentPageResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffPostPageResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffUserPageResponse;
import io.github.stoicmonkie.campuswari.auth.ClientInfo;
import io.github.stoicmonkie.campuswari.common.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Staff endpoints. A valid access token is required (see {@code SecurityConfig}); <b>who may do what is
 * decided in {@link ModerationService} from the role stored in the database</b>, not from the token's
 * {@code role} claim: moderators and admins for reports and content, admins only for suspending and
 * reinstating accounts. Everyone else gets 403.
 *
 * <p>Every action answers 204 and is idempotent; only an action that really changed something is audited.
 * The three listings (hidden posts, hidden comments, accounts) are reads: {@code {items, nextCursor}}, not audited;
 * the accounts listing is admin only.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final ModerationService moderation;

    public AdminController(ModerationService moderation) {
        this.moderation = moderation;
    }

    @GetMapping("/reports")
    public ReportPageResponse reports(@AuthenticationPrincipal Jwt jwt,
                                      @RequestParam(required = false) String status,
                                      @RequestParam(required = false) String cursor,
                                      @RequestParam(required = false) Integer limit) {
        return moderation.listReports(CurrentUser.id(jwt), status, cursor, limit);
    }

    @GetMapping("/posts")
    public StaffPostPageResponse hiddenPosts(@AuthenticationPrincipal Jwt jwt,
                                             @RequestParam(required = false) String status,
                                             @RequestParam(required = false) String cursor,
                                             @RequestParam(required = false) Integer limit) {
        return moderation.listPosts(CurrentUser.id(jwt), status, cursor, limit);
    }

    @GetMapping("/comments")
    public StaffCommentPageResponse hiddenComments(@AuthenticationPrincipal Jwt jwt,
                                                   @RequestParam(required = false) String status,
                                                   @RequestParam(required = false) String cursor,
                                                   @RequestParam(required = false) Integer limit) {
        return moderation.listComments(CurrentUser.id(jwt), status, cursor, limit);
    }

    @GetMapping("/users")
    public StaffUserPageResponse users(@AuthenticationPrincipal Jwt jwt,
                                       @RequestParam(required = false) String status,
                                       @RequestParam(required = false) String q,
                                       @RequestParam(required = false) String cursor,
                                       @RequestParam(required = false) Integer limit) {
        return moderation.listUsers(CurrentUser.id(jwt), status, q, cursor, limit);
    }

    @PostMapping("/reports/{id}/resolve")
    public ResponseEntity<Void> resolve(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                        @Valid @RequestBody ResolveReportRequest request, HttpServletRequest http) {
        moderation.resolveReport(CurrentUser.id(jwt), id, request.resolution(), ClientInfo.from(http));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/posts/{id}/hide")
    public ResponseEntity<Void> hidePost(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, HttpServletRequest http) {
        moderation.hidePost(CurrentUser.id(jwt), id, ClientInfo.from(http));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/posts/{id}/unhide")
    public ResponseEntity<Void> unhidePost(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, HttpServletRequest http) {
        moderation.unhidePost(CurrentUser.id(jwt), id, ClientInfo.from(http));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/comments/{id}/hide")
    public ResponseEntity<Void> hideComment(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, HttpServletRequest http) {
        moderation.hideComment(CurrentUser.id(jwt), id, ClientInfo.from(http));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/comments/{id}/unhide")
    public ResponseEntity<Void> unhideComment(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, HttpServletRequest http) {
        moderation.unhideComment(CurrentUser.id(jwt), id, ClientInfo.from(http));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/users/{id}/suspend")
    public ResponseEntity<Void> suspend(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, HttpServletRequest http) {
        moderation.suspendUser(CurrentUser.id(jwt), id, ClientInfo.from(http));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/users/{id}/reinstate")
    public ResponseEntity<Void> reinstate(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, HttpServletRequest http) {
        moderation.reinstateUser(CurrentUser.id(jwt), id, ClientInfo.from(http));
        return ResponseEntity.noContent().build();
    }
}
