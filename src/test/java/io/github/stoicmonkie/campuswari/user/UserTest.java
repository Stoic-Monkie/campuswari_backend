package io.github.stoicmonkie.campuswari.user;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UserTest {

    private static User user(UserStatus status, Instant verifiedAt) {
        Instant now = Instant.now();
        return new User(UUID.randomUUID(), "ada@example.edu", "ada", "Ada", "{argon2}$argon2id$SECRETHASH",
                null, null, Role.STUDENT, status, verifiedAt, 0, null, null, now, now, now);
    }

    @Test
    void toStringNeverContainsTheEmailOrThePasswordHash() {
        String text = user(UserStatus.ACTIVE, null).toString();

        assertThat(text).contains("ada").doesNotContain("example.edu").doesNotContain("SECRETHASH")
                .doesNotContain("argon2");
    }

    @Test
    void onlyActiveUsersAreActive() {
        assertThat(user(UserStatus.ACTIVE, null).isActive()).isTrue();
        assertThat(user(UserStatus.SUSPENDED, null).isActive()).isFalse();
        assertThat(user(UserStatus.DELETED, null).isActive()).isFalse();
    }

    @Test
    void emailVerifiedFollowsTheTimestamp() {
        assertThat(user(UserStatus.ACTIVE, null).isEmailVerified()).isFalse();
        assertThat(user(UserStatus.ACTIVE, Instant.now()).isEmailVerified()).isTrue();
    }
}
