package io.github.stoicmonkie.campuswari.abuse;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * Works out the real client address.
 *
 * <p><b>The rule:</b> {@code X-Forwarded-For} is believed only when the TCP connection itself comes
 * from one of {@code app.abuse.trusted-proxies}. Any client can type that header, so from anyone else
 * it is ignored and the connection address is used. Without this, an attacker would pick a new
 * fake address for every request and never hit a per-IP limit.
 *
 * <p><b>Reading the header.</b> Each proxy appends the address it received the request from, so the
 * header reads {@code client, proxy1, proxy2} and the left side is attacker-controlled. We walk from the
 * <i>right</i>, skipping our own trusted proxies, and the first address that is not ours is the client.
 * Anything malformed (not an IP literal, empty element, absurdly long chain) makes us fall back to the
 * connection address: a shared bucket for the proxy is a safe failure, a guessed identity is not.
 *
 * <p>Spring's own {@code server.forward-headers-strategy} stays {@code none}: it would rewrite the
 * remote address for every request without this peer check.
 */
@Component
public class ClientIpResolver {

    private static final String FORWARDED_FOR = "X-Forwarded-For";
    private static final int MAX_HOPS = 20;

    private final List<IpAddresses.Cidr> trusted;

    public ClientIpResolver(AbuseProperties props) {
        this.trusted = props.trustedProxies().stream().map(IpAddresses::parseCidr).toList();
    }

    /** The client address as text, or {@code null} if the container gave none. */
    public String resolve(HttpServletRequest request) {
        String remote = stripZone(request.getRemoteAddr());
        if (trusted.isEmpty() || remote == null) {
            return remote;
        }
        byte[] peer = IpAddresses.parseLiteral(remote);
        if (peer == null || !isTrusted(peer)) {
            return remote;   // not one of our proxies: the header is just client-supplied text
        }

        List<String> hops = forwardedHops(request);
        if (hops == null) {
            return remote;
        }
        byte[] chosen = null;
        for (int i = hops.size() - 1; i >= 0; i--) {
            byte[] hop = IpAddresses.parseLiteral(hops.get(i));
            if (hop == null) {
                return remote;
            }
            chosen = hop;
            if (!isTrusted(hop)) {
                break;
            }
        }
        return chosen == null ? remote : IpAddresses.format(chosen);
    }

    private boolean isTrusted(byte[] address) {
        for (IpAddresses.Cidr cidr : trusted) {
            if (cidr.contains(address)) {
                return true;
            }
        }
        return false;
    }

    /** All elements of all {@code X-Forwarded-For} headers, in order; null if malformed or too long. */
    private static List<String> forwardedHops(HttpServletRequest request) {
        Enumeration<String> headers = request.getHeaders(FORWARDED_FOR);
        List<String> hops = new ArrayList<>();
        if (headers == null) {
            return hops;
        }
        while (headers.hasMoreElements()) {
            for (String part : headers.nextElement().split(",", -1)) {
                String hop = part.strip();
                if (hop.isEmpty() || hops.size() >= MAX_HOPS) {
                    return null;
                }
                hops.add(hop);
            }
        }
        return hops;
    }

    private static String stripZone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        int zone = raw.indexOf('%');
        return zone > 0 ? raw.substring(0, zone) : raw;
    }
}
