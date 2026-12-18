package io.github.stoicmonkie.campuswari.auth;

/**
 * How the refresh token reaches the client.
 *
 * <ul>
 *   <li>{@link #BODY}: in the JSON response. For mobile apps, which keep it in the platform's secure
 *       storage (Keychain / Keystore) and send it back in a JSON body.</li>
 *   <li>{@link #COOKIE}: in an httpOnly cookie that JavaScript can never read, so an XSS bug cannot
 *       steal it. For the web client. Costs a CSRF defence (see {@link RefreshCookies}).</li>
 * </ul>
 */
public enum TokenDelivery {
    BODY,
    COOKIE
}
