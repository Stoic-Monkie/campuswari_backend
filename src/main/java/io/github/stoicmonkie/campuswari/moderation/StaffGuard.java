package io.github.stoicmonkie.campuswari.moderation;

import io.github.stoicmonkie.campuswari.exception.ForbiddenException;
import io.github.stoicmonkie.campuswari.user.Role;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserService;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Who may use the staff endpoints, decided in one place.
 *
 * <p><b>The role is read from the database on every call, never from the token's {@code role} claim.</b>
 * The claim can be up to 15 minutes old: trusting it would let a demoted moderator keep working, and make a
 * newly promoted one wait for a new token. A token that merely <i>claims</i> ADMIN for a student gets 403
 * (tested). The account must also still be ACTIVE ({@code getActiveUser} gives 401 otherwise), so a suspended
 * moderator is out immediately.
 *
 * <p>No endpoint in this application grants or changes a role. Roles are set directly in the database.
 */
@Component
public class StaffGuard {

    private final UserService users;

    public StaffGuard(UserService users) {
        this.users = users;
    }

    /** Moderator or admin. */
    public User requireStaff(UUID callerId) {
        User caller = users.getActiveUser(callerId);
        if (caller.role() != Role.MODERATOR && caller.role() != Role.ADMIN) {
            throw denied();
        }
        return caller;
    }

    /** Admin only. */
    public User requireAdmin(UUID callerId) {
        User caller = users.getActiveUser(callerId);
        if (caller.role() != Role.ADMIN) {
            throw denied();
        }
        return caller;
    }

    private static ForbiddenException denied() {
        return new ForbiddenException("You do not have permission to do this.");
    }
}
