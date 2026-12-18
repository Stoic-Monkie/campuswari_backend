package io.github.stoicmonkie.campuswari.maintenance;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MaintenancePropertiesTest {

    private static MaintenanceProperties defaults() {
        return new MaintenanceProperties(null, null, null, null, null, null, null, null);
    }

    @Test
    void defaultsAreSensible() {
        MaintenanceProperties p = defaults();

        assertThat(p.enabled()).isTrue();
        assertThat(p.cron()).isEqualTo("0 17 3 * * *");
        assertThat(p.expiredTokenGrace()).isEqualTo(Duration.ofDays(1));
        assertThat(p.auditRetention()).isEqualTo(Duration.ofDays(180));
        assertThat(p.rateLimitAuditRetention()).isEqualTo(Duration.ofDays(30));
        assertThat(p.unverifiedAccountMaxAge()).isEqualTo(Duration.ofDays(7));
        assertThat(p.uploadGrace()).isEqualTo(Duration.ofDays(1));
        assertThat(p.batchSize()).isEqualTo(1000);
    }

    @Test
    void blankCronFallsBackToTheDefaultAndABadOneIsRefused() {
        assertThat(new MaintenanceProperties(true, "  ", null, null, null, null, null, null).cron()).isEqualTo("0 17 3 * * *");
        assertThatThrownBy(() -> new MaintenanceProperties(true, "every day", null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MaintenanceProperties(true, "0 17 3 * *", null, null, null, null, null, null))   // five fields
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void limitsAreRangeChecked() {
        assertThatThrownBy(() -> new MaintenanceProperties(null, null, Duration.ofDays(-1), null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MaintenanceProperties(null, null, Duration.ofDays(60), null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MaintenanceProperties(null, null, null, Duration.ofDays(1), null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MaintenanceProperties(null, null, null, null, Duration.ofHours(1), null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MaintenanceProperties(null, null, null, null, null, Duration.ofHours(24), null, null))   // shorter than the verification link allows
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MaintenanceProperties(null, null, null, null, null, null, Duration.ofMinutes(5), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MaintenanceProperties(null, null, null, null, null, null, null, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MaintenanceProperties(null, null, null, null, null, null, null, 100_000))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void canBeSwitchedOff() {
        assertThat(new MaintenanceProperties(false, null, null, null, null, null, null, null).enabled()).isFalse();
    }
}
