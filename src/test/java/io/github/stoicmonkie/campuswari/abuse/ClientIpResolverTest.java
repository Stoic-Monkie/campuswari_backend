package io.github.stoicmonkie.campuswari.abuse;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpResolverTest {

    private static ClientIpResolver resolver(String... trustedProxies) {
        return new ClientIpResolver(new AbuseProperties(null, List.of(trustedProxies), null, null));
    }

    private static MockHttpServletRequest request(String remote, String... forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remote);
        for (String header : forwardedFor) {
            request.addHeader("X-Forwarded-For", header);
        }
        return request;
    }

    @Test
    void withNoTrustedProxiesTheHeaderIsNeverBelieved() {
        assertThat(resolver().resolve(request("203.0.113.9", "1.2.3.4"))).isEqualTo("203.0.113.9");
    }

    @Test
    void aClientCannotChooseItsOwnIdentityByTypingTheHeader() {
        // The peer is not one of our proxies, so whatever it says in the header is just text.
        assertThat(resolver("10.0.0.5").resolve(request("203.0.113.9", "1.2.3.4"))).isEqualTo("203.0.113.9");
    }

    @Test
    void aTrustedProxyVouchesForTheClientItSawAndAnyFakeAddressesToTheLeftAreIgnored() {
        var r = resolver("10.0.0.5");
        assertThat(r.resolve(request("10.0.0.5", "198.51.100.7"))).isEqualTo("198.51.100.7");
        // The client typed "1.1.1.1" itself; the proxy appended the address it actually saw.
        assertThat(r.resolve(request("10.0.0.5", "1.1.1.1, 198.51.100.7"))).isEqualTo("198.51.100.7");
    }

    @Test
    void chainsOfTrustedProxiesAreSkippedFromTheRight() {
        var r = resolver("10.0.0.0/8");
        assertThat(r.resolve(request("10.0.0.5", "198.51.100.7, 10.0.0.9"))).isEqualTo("198.51.100.7");
        assertThat(r.resolve(request("10.0.0.5", "198.51.100.7", "10.0.0.9"))).isEqualTo("198.51.100.7");   // two header lines
    }

    @Test
    void withNoHeaderTheProxyItselfIsTheAddress() {
        assertThat(resolver("10.0.0.5").resolve(request("10.0.0.5"))).isEqualTo("10.0.0.5");
    }

    @Test
    void ifEveryHopIsTrustedTheLeftmostIsUsed() {
        assertThat(resolver("10.0.0.0/8").resolve(request("10.0.0.5", "10.1.1.1, 10.2.2.2"))).isEqualTo("10.1.1.1");
    }

    @Test
    void anythingMalformedFallsBackToTheConnectionAddress() {
        var r = resolver("10.0.0.5");
        for (String bad : new String[]{"not-an-ip", "evil.example.com", "198.51.100.7, ", ",198.51.100.7",
                "198.51.100.7:8080", "198.51.100.7, localhost", "300.1.1.1"}) {
            assertThat(r.resolve(request("10.0.0.5", bad))).as(bad).isEqualTo("10.0.0.5");
        }
    }

    @Test
    void absurdlyLongChainsAreNotTrusted() {
        String chain = String.join(", ", java.util.Collections.nCopies(25, "198.51.100.7"));
        assertThat(resolver("10.0.0.5").resolve(request("10.0.0.5", chain))).isEqualTo("10.0.0.5");
    }

    @Test
    void ipv6ClientsAreSupportedAndZoneIdsDropped() {
        var r = resolver("10.0.0.5");
        assertThat(r.resolve(request("10.0.0.5", "2001:db8::7"))).isEqualTo("2001:db8:0:0:0:0:0:7");
        assertThat(resolver().resolve(request("fe80::1%eth0"))).isEqualTo("fe80::1");
    }
}
