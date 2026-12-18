package io.github.stoicmonkie.campuswari.auth;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ClientInfoTest {

    @Test
    void userAgentLosesControlCharactersAndIsCapped() {
        assertThat(ClientInfo.sanitiseUserAgent("Mozilla/5.0\r\nX-Injected: yes\u0000")).isEqualTo("Mozilla/5.0X-Injected: yes");
        assertThat(ClientInfo.sanitiseUserAgent("a".repeat(1000))).hasSize(255);
    }

    @Test
    void blankOrMissingUserAgentBecomesNull() {
        assertThat(ClientInfo.sanitiseUserAgent(null)).isNull();
        assertThat(ClientInfo.sanitiseUserAgent("  \t ")).isNull();
    }

    @Test
    void ipv6ZoneIdIsDroppedBecausePostgresInetRejectsIt() {
        assertThat(ClientInfo.sanitiseAddress("fe80::1%eth0")).isEqualTo("fe80::1");
        assertThat(ClientInfo.sanitiseAddress("127.0.0.1")).isEqualTo("127.0.0.1");
        assertThat(ClientInfo.sanitiseAddress(null)).isNull();
    }
}
