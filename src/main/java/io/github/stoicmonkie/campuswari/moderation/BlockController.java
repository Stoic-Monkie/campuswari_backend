package io.github.stoicmonkie.campuswari.moderation;

import io.github.stoicmonkie.campuswari.abuse.RateLimits;
import io.github.stoicmonkie.campuswari.abuse.RateRule;
import io.github.stoicmonkie.campuswari.moderation.dto.BlockedUserPageResponse;
import io.github.stoicmonkie.campuswari.auth.ClientInfo;
import io.github.stoicmonkie.campuswari.common.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Every endpoint requires a valid access token (see {@code SecurityConfig}). The caller is always the
 * token's user; there is no way to block "as" someone else. Blocking and unblocking share one
 * per-account rate bucket (the per-address filter only covers {@code /api/auth}).
 *
 * <p>{@code PUT} and {@code DELETE} both answer 204 and are idempotent.
 */
@RestController
public class BlockController {

    private final BlockService blocks;
    private final RateLimits limits;

    public BlockController(BlockService blocks, RateLimits limits) {
        this.blocks = blocks;
        this.limits = limits;
    }

    @PutMapping("/api/users/{id}/block")
    public ResponseEntity<Void> block(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, HttpServletRequest http) {
        UUID userId = CurrentUser.id(jwt);
        limits.enforce(RateRule.BLOCK_USER, "u:" + userId, ClientInfo.from(http));
        blocks.block(userId, id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/api/users/{id}/block")
    public ResponseEntity<Void> unblock(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, HttpServletRequest http) {
        UUID userId = CurrentUser.id(jwt);
        limits.enforce(RateRule.BLOCK_USER, "u:" + userId, ClientInfo.from(http));
        blocks.unblock(userId, id);
        return ResponseEntity.noContent().build();
    }

    /** Only the people the caller blocked, never who blocked the caller. */
    @GetMapping("/api/users/me/blocks")
    public BlockedUserPageResponse list(@AuthenticationPrincipal Jwt jwt,
                                        @RequestParam(required = false) String cursor,
                                        @RequestParam(required = false) Integer limit) {
        return blocks.list(CurrentUser.id(jwt), cursor, limit);
    }
}
