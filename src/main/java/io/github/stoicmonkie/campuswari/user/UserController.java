package io.github.stoicmonkie.campuswari.user;

import io.github.stoicmonkie.campuswari.exception.UnauthorizedException;
import io.github.stoicmonkie.campuswari.moderation.BlockService;
import io.github.stoicmonkie.campuswari.user.dto.MeResponse;
import io.github.stoicmonkie.campuswari.user.dto.UpdateProfileRequest;
import io.github.stoicmonkie.campuswari.user.dto.UserProfileResponse;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Every endpoint here requires a valid access token (see {@code SecurityConfig}).
 *
 * <p>"Who am I" always comes from the verified token, never from the request: there is no
 * {@code PATCH /api/users/{id}}, so there is no id to tamper with. {@code /me} is matched before
 * {@code /{username}}, and "me" is on the reserved-username list so the two can never collide.
 */
@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserService users;
    private final BlockService blocks;

    public UserController(UserService users, BlockService blocks) {
        this.users = users;
        this.blocks = blocks;
    }

    @GetMapping("/me")
    public MeResponse me(@AuthenticationPrincipal Jwt jwt) {
        return MeResponse.from(users.getActiveUser(currentUserId(jwt)));
    }

    @PatchMapping("/me")
    public MeResponse updateMe(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody UpdateProfileRequest request) {
        return MeResponse.from(users.updateProfile(currentUserId(jwt), request));
    }

    @GetMapping("/{username}")
    public UserProfileResponse profile(@AuthenticationPrincipal Jwt jwt, @PathVariable String username) {
        User profile = users.getPublicProfile(username);
        blocks.requireNoBlock(currentUserId(jwt), profile.id());   // blocked either way: same 404 as unknown
        return UserProfileResponse.from(profile);
    }

    private static UUID currentUserId(Jwt jwt) {
        try {
            return UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException e) {
            throw new UnauthorizedException("Authentication is required.");
        }
    }
}
