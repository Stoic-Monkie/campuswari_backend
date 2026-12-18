package io.github.stoicmonkie.campuswari.auth;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Where a login came from, stored next to the refresh token so a user (and later a moderator) can
 * recognise a session.
 *
 * <p>The address is the one the rate-limit filter resolved ({@code ClientIpResolver}): the TCP peer,
 * or, only when that peer is one of our configured trusted proxies, the client it reports in
 * {@code X-Forwarded-For}. Where the filter did not run (some tests), it falls back to the TCP peer.
 *
 * <p>Both values come from the client or network, so they are sanitised before storage.
 */
public record ClientInfo(String userAgent, String ipAddress) {

    private static final int MAX_USER_AGENT_LENGTH = 255;

    /** Request attribute under which {@code RateLimitFilter} stores the resolved client address. */
    public static final String RESOLVED_IP_ATTRIBUTE = ClientInfo.class.getName() + ".clientIp";

    public static ClientInfo from(HttpServletRequest request) {
        Object resolved = request.getAttribute(RESOLVED_IP_ATTRIBUTE);
        String address = resolved instanceof String text ? text : request.getRemoteAddr();
        return new ClientInfo(sanitiseUserAgent(request.getHeader("User-Agent")), sanitiseAddress(address));
    }

    static String sanitiseUserAgent(String raw) {
        if (raw == null) {
            return null;
        }
        // Remove control characters (log and terminal injection) and cap the length.
        String cleaned = raw.replaceAll("\\p{Cntrl}", "").strip();
        if (cleaned.isEmpty()) {
            return null;
        }
        return cleaned.length() > MAX_USER_AGENT_LENGTH ? cleaned.substring(0, MAX_USER_AGENT_LENGTH) : cleaned;
    }

    /** Drops an IPv6 zone id ("fe80::1%eth0"), which PostgreSQL's inet type does not accept. */
    static String sanitiseAddress(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        int zone = raw.indexOf('%');
        return zone > 0 ? raw.substring(0, zone) : raw;
    }
}
