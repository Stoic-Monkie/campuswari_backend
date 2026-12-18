package io.github.stoicmonkie.campuswari.user;

import io.github.stoicmonkie.campuswari.common.TextRules;
import io.github.stoicmonkie.campuswari.media.UploadClaims;
import io.github.stoicmonkie.campuswari.media.UploadPurpose;
import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.exception.ForbiddenException;
import io.github.stoicmonkie.campuswari.exception.NotFoundException;
import io.github.stoicmonkie.campuswari.exception.UnauthorizedException;
import io.github.stoicmonkie.campuswari.user.dto.UpdateProfileRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class UserService {

    static final int DISPLAY_NAME_MAX = 60;
    static final int BIO_MAX = 300;

    private final UserRepository users;
    private final UploadClaims uploads;

    public UserService(UserRepository users, UploadClaims uploads) {
        this.uploads = uploads;
        this.users = users;
    }

    /**
     * The user a valid token belongs to. A token can outlive its account (suspended, deleted), so a
     * missing or non-ACTIVE user is treated as "not authenticated", which tells the client to log in
     * again without saying why.
     */
    public User getActiveUser(UUID id) {
        return users.findById(id)
                .filter(User::isActive)
                .orElseThrow(UserService::notAuthenticated);
    }

    /**
     * Public profile lookup. Unknown, malformed, reserved, suspended and deleted users all give the
     * same "not found", so the endpoint cannot be used to learn anything beyond what is public.
     */
    public User getPublicProfile(String rawUsername) {
        String username = UsernamePolicy.normalise(rawUsername);
        if (!UsernamePolicy.isWellFormed(username)) {
            throw userNotFound();
        }
        return users.findByUsername(username)
                .filter(User::isActive)
                .orElseThrow(UserService::userNotFound);
    }

    /**
     * An ACTIVE user named by id, for actions on another user (blocking). Unknown, suspended and deleted
     * all give the same "not found".
     */
    public User getActiveUserById(UUID id) {
        return users.findById(id)
                .filter(User::isActive)
                .orElseThrow(UserService::userNotFound);
    }

    /**
     * Suspends an account (called by ModerationService after it checked the caller is an admin). Unknown
     * and deleted accounts are 404; an ADMIN account cannot be suspended through the API (403), so a
     * mistaken or hijacked admin cannot lock every admin out.
     *
     * @return false if the account was already suspended
     */
    @Transactional
    public boolean suspend(UUID targetId) {
        User target = existingAccount(targetId);
        if (target.role() == Role.ADMIN) {
            throw new ForbiddenException("Admin accounts cannot be suspended.");
        }
        return users.suspend(targetId);
    }

    /** @return false if the account was not suspended (already active) */
    @Transactional
    public boolean reinstate(UUID targetId) {
        existingAccount(targetId);
        return users.reinstate(targetId);
    }

    private User existingAccount(UUID id) {
        return users.findById(id)
                .filter(u -> u.status() != UserStatus.DELETED)
                .orElseThrow(UserService::userNotFound);
    }

    @Transactional
    public User updateProfile(UUID id, UpdateProfileRequest request) {
        if (request.displayName() == null && request.bio() == null && request.avatarUploadId() == null) {
            throw new BadRequestException("Nothing to update.");
        }

        String displayName = request.displayName() == null ? null : cleanDisplayName(request.displayName());

        boolean setBio = request.bio() != null;
        String bio = null;
        if (setBio) {
            bio = TextRules.clean("bio", request.bio(), true);
            requireMaxLength("bio", bio, BIO_MAX);
            if (bio.isEmpty()) {
                bio = null;   // empty string means "clear it"
            }
        }

        // Claimed in this same transaction: if the update fails, the upload is not used up.
        boolean setAvatar = request.avatarUploadId() != null;
        String avatarUrl = setAvatar ? uploads.claim(id, request.avatarUploadId(), UploadPurpose.AVATAR) : null;

        return users.updateProfile(id, displayName, setBio, bio, setAvatar, avatarUrl)
                .orElseThrow(UserService::notAuthenticated);
    }

    /** Shared by profile updates and registration, so a display name means the same thing everywhere. */
    public static String cleanDisplayName(String raw) {
        String name = TextRules.clean("displayName", raw, false);
        if (name.isEmpty()) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "displayName must not be blank.");
        }
        requireMaxLength("displayName", name, DISPLAY_NAME_MAX);
        return name;
    }

    // ---- helpers ----

    private static void requireMaxLength(String field, String value, int max) {
        if (value.codePointCount(0, value.length()) > max) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED,
                    field + " must be at most " + max + " characters.");
        }
    }

    private static UnauthorizedException notAuthenticated() {
        return new UnauthorizedException("Authentication is required.");
    }

    private static NotFoundException userNotFound() {
        return new NotFoundException("User not found.");
    }
}
