package io.github.stoicmonkie.campuswari.abuse;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strict IP-literal parsing with <b>no DNS lookups, ever</b>.
 *
 * <p>{@code InetAddress.getByName(text)} is not safe for untrusted text: for a string it cannot parse as a
 * literal (even one containing a colon) it may fall through to a hostname lookup over the network. A hostile
 * {@code X-Forwarded-For} value must never be able to cause that, so both IPv4 and IPv6 are parsed here by
 * hand. Anything that is not a well-formed literal is simply "not an address" ({@code null}). The only
 * {@code InetAddress} call left is {@code getByAddress(byte[])}, which takes raw bytes and resolves nothing.
 */
public final class IpAddresses {

    private static final Pattern IPV4 = Pattern.compile(
            "^(0|[1-9]\\d{0,2})\\.(0|[1-9]\\d{0,2})\\.(0|[1-9]\\d{0,2})\\.(0|[1-9]\\d{0,2})$");
    private static final Pattern HEX_GROUP = Pattern.compile("^[0-9A-Fa-f]{1,4}$");

    private IpAddresses() {
    }

    /** A network, for example {@code 10.0.0.0/8}; a bare address means "exactly this host". */
    public record Cidr(byte[] network, int prefix) {

        public boolean contains(byte[] address) {
            if (address == null || address.length != network.length) {
                return false;
            }
            int fullBytes = prefix / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (address[i] != network[i]) {
                    return false;
                }
            }
            int remainingBits = prefix % 8;
            if (remainingBits == 0) {
                return true;
            }
            int mask = (0xFF << (8 - remainingBits)) & 0xFF;
            return (address[fullBytes] & mask) == (network[fullBytes] & mask);
        }
    }

    /** The 4 or 16 bytes of an IP literal, or {@code null} if the text is anything else. */
    public static byte[] parseLiteral(String text) {
        if (text == null) {
            return null;
        }
        byte[] v4 = parseIpv4(text);
        if (v4 != null) {
            return v4;
        }
        return text.indexOf(':') >= 0 ? parseIpv6(text) : null;
    }

    private static byte[] parseIpv4(String text) {
        Matcher m = IPV4.matcher(text);
        if (!m.matches()) {
            return null;
        }
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            int octet = Integer.parseInt(m.group(i + 1));
            if (octet > 255) {
                return null;
            }
            bytes[i] = (byte) octet;
        }
        return bytes;
    }

    /** RFC 4291 text forms: up to eight groups, one "::" at most, optional dotted IPv4 tail. No zone ids. */
    private static byte[] parseIpv6(String text) {
        if (text.length() < 2 || text.length() > 45) {
            return null;
        }
        int gap = text.indexOf("::");
        if (gap >= 0 && text.indexOf("::", gap + 1) >= 0) {
            return null;   // two gaps, or ":::"
        }
        List<Integer> head;
        List<Integer> tail = List.of();
        if (gap < 0) {
            head = groups(text, true);
            if (head == null || head.size() != 8) {
                return null;
            }
        } else {
            head = groups(text.substring(0, gap), false);
            tail = groups(text.substring(gap + 2), true);
            if (head == null || tail == null || head.size() + tail.size() > 7) {
                return null;   // "::" must stand for at least one group
            }
        }
        int[] all = new int[8];
        for (int i = 0; i < head.size(); i++) {
            all[i] = head.get(i);
        }
        for (int i = 0; i < tail.size(); i++) {
            all[8 - tail.size() + i] = tail.get(i);
        }
        byte[] bytes = new byte[16];
        for (int i = 0; i < 8; i++) {
            bytes[2 * i] = (byte) (all[i] >> 8);
            bytes[2 * i + 1] = (byte) all[i];
        }
        return unmapIpv4(bytes);
    }

    /** One side of a "::": colon-separated 16-bit groups; a dotted IPv4 is allowed only as the very last item. */
    private static List<Integer> groups(String part, boolean ipv4TailAllowed) {
        List<Integer> out = new ArrayList<>();
        if (part.isEmpty()) {
            return out;
        }
        String[] items = part.split(":", -1);
        for (int i = 0; i < items.length; i++) {
            String item = items[i];
            if (item.indexOf('.') >= 0) {
                byte[] v4 = (ipv4TailAllowed && i == items.length - 1) ? parseIpv4(item) : null;
                if (v4 == null) {
                    return null;
                }
                out.add(((v4[0] & 0xFF) << 8) | (v4[1] & 0xFF));
                out.add(((v4[2] & 0xFF) << 8) | (v4[3] & 0xFF));
            } else {
                if (!HEX_GROUP.matcher(item).matches()) {
                    return null;
                }
                out.add(Integer.parseInt(item, 16));
            }
        }
        return out;
    }

    /** {@code ::ffff:a.b.c.d} is the same host as {@code a.b.c.d}: treat it so, as one key and one trust decision. */
    private static byte[] unmapIpv4(byte[] v6) {
        for (int i = 0; i < 10; i++) {
            if (v6[i] != 0) {
                return v6;
            }
        }
        if ((v6[10] & 0xFF) == 0xFF && (v6[11] & 0xFF) == 0xFF) {
            return new byte[]{v6[12], v6[13], v6[14], v6[15]};
        }
        return v6;
    }

    /** @throws IllegalArgumentException if the text is not an address or {@code address/prefix} */
    public static Cidr parseCidr(String text) {
        int slash = text.indexOf('/');
        byte[] network = parseLiteral(slash < 0 ? text : text.substring(0, slash));
        if (network == null) {
            throw new IllegalArgumentException("not an IP address or CIDR range: " + text);
        }
        int max = network.length * 8;
        int prefix = max;
        if (slash >= 0) {
            try {
                prefix = Integer.parseInt(text.substring(slash + 1));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("bad CIDR prefix: " + text);
            }
            if (prefix < 0 || prefix > max) {
                throw new IllegalArgumentException("bad CIDR prefix: " + text);
            }
        }
        return new Cidr(network, prefix);
    }

    /** Canonical text for 4 or 16 address bytes (what PostgreSQL's {@code inet} accepts). */
    public static String format(byte[] address) {
        try {
            return InetAddress.getByAddress(address).getHostAddress();   // raw bytes: no lookup
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("not an address", e);
        }
    }

    /**
     * The identity a rate limit counts against. IPv4: the address. IPv6: the /64 prefix, because one
     * household or attacker normally controls a whole /64 and could otherwise rotate through 2^64
     * addresses to dodge the limit.
     */
    public static String rateLimitKey(String ip) {
        byte[] bytes = parseLiteral(ip);
        if (bytes == null) {
            return "unknown";
        }
        if (bytes.length == 4) {
            return format(bytes);
        }
        return "v6/" + HexFormat.of().formatHex(bytes, 0, 8);
    }
}
