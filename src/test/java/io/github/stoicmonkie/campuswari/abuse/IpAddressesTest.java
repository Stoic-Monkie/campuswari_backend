package io.github.stoicmonkie.campuswari.abuse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IpAddressesTest {

    @Test
    void parsesIpv4AndIpv6Literals() {
        assertThat(IpAddresses.parseLiteral("203.0.113.9")).hasSize(4);
        assertThat(IpAddresses.parseLiteral("2001:db8::1")).hasSize(16);
        assertThat(IpAddresses.parseLiteral("::ffff:203.0.113.9")).hasSize(4);   // IPv4-mapped counts as IPv4
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "localhost", "example.com", "internal.example.edu", "1.2.3", "1.2.3.4.5",
            "256.1.1.1", "01.2.3.4", "1.2.3.4 ", "1.2.3.4:80", "fe80::1%eth0", "1:2:3", ":::::", "g::1",
            "0x7f.0.0.1", "2130706433", "-1.2.3.4", "198.51.100.7:8080", "1:2:3:4:5:6:7:8:9", "1:2:3:4:5:6:7",
            "12345::", "1.2.3.4::", ":::", "a::b::c", ":1:2:3:4:5:6:7", "1:2:3:4:5:6:7:", "1:2:3:4:5:6:7:8::",
            "[2001:db8::1]"})
    void rejectsAnythingThatIsNotAnIpLiteral_andNeverResolvesNames(String text) {
        assertThat(IpAddresses.parseLiteral(text)).isNull();
    }

    @Test
    void acceptsEveryStandardIpv6Spelling() {
        for (String text : new String[]{"::", "::1", "1::", "1:2:3:4:5:6:7:8", "1:2:3:4:5:6:7::", "2001:DB8::1",
                "2001:db8:0:0:0:0:0:1", "::1.2.3.4"}) {
            assertThat(IpAddresses.parseLiteral(text)).as(text).hasSize(16);
        }
        assertThat(IpAddresses.parseLiteral("2001:DB8::1")).isEqualTo(IpAddresses.parseLiteral("2001:db8:0:0:0:0:0:1"));
    }

    @Test
    void anIpv4MappedIpv6AddressIsTheSameHostAsItsIpv4Form() {
        assertThat(IpAddresses.parseLiteral("::ffff:203.0.113.9")).isEqualTo(IpAddresses.parseLiteral("203.0.113.9"));
        assertThat(IpAddresses.rateLimitKey("::ffff:203.0.113.9")).isEqualTo("203.0.113.9");
    }

    @Test
    void nullIsNotAnAddress() {
        assertThat(IpAddresses.parseLiteral(null)).isNull();
    }

    @Test
    void cidrMatchingRespectsThePrefixLength() {
        var ten = IpAddresses.parseCidr("10.0.0.0/8");
        assertThat(ten.contains(IpAddresses.parseLiteral("10.200.1.1"))).isTrue();
        assertThat(ten.contains(IpAddresses.parseLiteral("11.0.0.1"))).isFalse();

        var odd = IpAddresses.parseCidr("192.168.4.0/22");   // 192.168.4.0 to 192.168.7.255
        assertThat(odd.contains(IpAddresses.parseLiteral("192.168.7.255"))).isTrue();
        assertThat(odd.contains(IpAddresses.parseLiteral("192.168.8.0"))).isFalse();

        var v6 = IpAddresses.parseCidr("2001:db8::/32");
        assertThat(v6.contains(IpAddresses.parseLiteral("2001:db8:ffff::1"))).isTrue();
        assertThat(v6.contains(IpAddresses.parseLiteral("2001:db9::1"))).isFalse();
    }

    @Test
    void aBareAddressMeansExactlyThatHost_andFamiliesDoNotMix() {
        var host = IpAddresses.parseCidr("10.1.2.3");
        assertThat(host.contains(IpAddresses.parseLiteral("10.1.2.3"))).isTrue();
        assertThat(host.contains(IpAddresses.parseLiteral("10.1.2.4"))).isFalse();
        assertThat(IpAddresses.parseCidr("10.0.0.0/8").contains(IpAddresses.parseLiteral("2001:db8::1"))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"nonsense", "10.0.0.0/33", "10.0.0.0/-1", "10.0.0.0/x", "::1/129", "example.com/8", "/8"})
    void badCidrIsRejectedAtStartup(String text) {
        assertThatThrownBy(() -> IpAddresses.parseCidr(text)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ipv6AddressesInTheSame64ShareOneRateLimitIdentity() {
        assertThat(IpAddresses.rateLimitKey("2001:db8:1:2:aaaa::1"))
                .isEqualTo(IpAddresses.rateLimitKey("2001:db8:1:2:bbbb:cccc:dddd:9"));
        assertThat(IpAddresses.rateLimitKey("2001:db8:1:2::1"))
                .isNotEqualTo(IpAddresses.rateLimitKey("2001:db8:1:3::1"));
    }

    @Test
    void ipv4KeyIsTheAddress_andGarbageSharesOneBucket() {
        assertThat(IpAddresses.rateLimitKey("203.0.113.9")).isEqualTo("203.0.113.9");
        assertThat(IpAddresses.rateLimitKey("garbage")).isEqualTo("unknown");
        assertThat(IpAddresses.rateLimitKey(null)).isEqualTo("unknown");
    }
}
