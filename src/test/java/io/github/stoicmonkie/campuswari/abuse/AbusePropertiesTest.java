package io.github.stoicmonkie.campuswari.abuse;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AbusePropertiesTest {

    @Test
    void everythingHasASafeDefault() {
        var props = new AbuseProperties(null, null, null, null);
        assertThat(props.enabled()).isTrue();
        assertThat(props.trustedProxies()).isEmpty();
        assertThat(props.maxTrackedKeys()).isEqualTo(100_000);
        for (RateRule rule : RateRule.values()) {
            assertThat(props.limit(rule)).isEqualTo(rule.defaultLimit());
        }
    }

    @Test
    void aRuleCanBeOverridden_othersKeepTheirDefaults() {
        var override = new AbuseProperties.Limit(5, Duration.ofMinutes(1));
        var props = new AbuseProperties(true, List.of(), Map.of("login-ip", override), null);
        assertThat(props.limit(RateRule.LOGIN_IP)).isEqualTo(override);
        assertThat(props.limit(RateRule.REGISTER_IP)).isEqualTo(RateRule.REGISTER_IP.defaultLimit());
    }

    @Test
    void aMisspeltRuleNameStopsStartup_soALimitIsNeverSilentlyMissing() {
        var limit = new AbuseProperties.Limit(5, Duration.ofMinutes(1));
        assertThatThrownBy(() -> new AbuseProperties(true, List.of(), Map.of("login-ipp", limit), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("login-ipp");
    }

    @Test
    void aBadTrustedProxyStopsStartup() {
        assertThatThrownBy(() -> new AbuseProperties(true, List.of("10.0.0.0/8", "proxy.example.com"), null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void blankProxyEntriesAreIgnored() {
        assertThat(new AbuseProperties(true, List.of(" 10.0.0.5 ", ""), null, null).trustedProxies())
                .containsExactly("10.0.0.5");
    }

    @Test
    void limitsMustBeSensible() {
        assertThatThrownBy(() -> new AbuseProperties.Limit(0, Duration.ofMinutes(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AbuseProperties.Limit(null, Duration.ofMinutes(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AbuseProperties.Limit(5, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AbuseProperties.Limit(5, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AbuseProperties.Limit(5, Duration.ofDays(30))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theKeyBoundCannotBeSetAbsurdlyLow() {
        assertThatThrownBy(() -> new AbuseProperties(true, List.of(), null, 10)).isInstanceOf(IllegalArgumentException.class);
    }
}
