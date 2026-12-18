package io.github.stoicmonkie.campuswari.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.github.stoicmonkie.campuswari.auth.AccountStateJwtDecoder;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * JWT signing and verification.
 *
 * <p>The decoder is built from a Nimbus processor on purpose, not from a convenience builder:
 * <ul>
 *   <li>it accepts <b>only ES256</b> and only our own public key (no algorithm confusion: an HS256
 *       token "signed" with the public key, or an {@code alg: none} token, is rejected);</li>
 *   <li>it requires {@code exp}, {@code iss}, {@code sub} and {@code jti}; Spring's timestamp
 *       validator alone would accept a token that has no expiry at all.</li>
 * </ul>
 *
 * <p>On top of that, {@link AccountStateJwtDecoder} (the {@code @Primary} decoder the API uses)
 * rejects tokens of suspended users and tokens issued before the user's {@code password_changed_at}.
 * It is a separate bean so this class stays free of database access and testable without one.
 */
@Configuration(proxyBeanMethods = false)
public class JwtConfig {

    private static final Logger log = LoggerFactory.getLogger(JwtConfig.class);

    /** Small tolerance for clock drift between servers. */
    static final Duration CLOCK_SKEW = Duration.ofSeconds(30);

    @Bean
    public ECKey jwtSigningKey(AppProperties props) {
        AppProperties.Jwt jwt = props.security().jwt();
        ECKey key = JwtKeyProvider.load(jwt.privateKey(), jwt.publicKey());
        log.info("Loaded JWT signing key kid={}", key.getKeyID());
        return key;
    }

    @Bean
    public JwtEncoder jwtEncoder(ECKey signingKey) {
        return new NimbusJwtEncoder(new ImmutableJWKSet<SecurityContext>(new JWKSet(signingKey)));
    }

    @Bean
    public JwtDecoder jwtDecoder(ECKey signingKey, AppProperties props, Clock clock) {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();

        // Verification key: public half only, algorithm pinned to ES256.
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(
                JWSAlgorithm.ES256,
                new ImmutableJWKSet<SecurityContext>(new JWKSet(signingKey.toPublicJWK()))));

        // Claims are validated by Spring's validators below (single source of truth).
        processor.setJWTClaimsSetVerifier((claims, context) -> {
        });

        NimbusJwtDecoder decoder = new NimbusJwtDecoder(processor);
        decoder.setJwtValidator(accessTokenValidator(props.security().jwt().issuer(), clock));
        return decoder;
    }

    @Bean
    @Primary
    public JwtDecoder accountStateJwtDecoder(@Qualifier("jwtDecoder") JwtDecoder signatureChecked, UserRepository users) {
        return new AccountStateJwtDecoder(signatureChecked, users);
    }

    public static OAuth2TokenValidator<Jwt> accessTokenValidator(String issuer, Clock clock) {
        JwtTimestampValidator timestamps = new JwtTimestampValidator(CLOCK_SKEW);
        timestamps.setClock(clock);

        return new DelegatingOAuth2TokenValidator<Jwt>(List.<OAuth2TokenValidator<Jwt>>of(
                timestamps,
                new JwtIssuerValidator(issuer),
                required(JwtClaimNames.EXP),
                required(JwtClaimNames.SUB),
                required(JwtClaimNames.JTI)));
    }

    private static OAuth2TokenValidator<Jwt> required(String claim) {
        return new JwtClaimValidator<Object>(claim, Objects::nonNull);
    }
}
