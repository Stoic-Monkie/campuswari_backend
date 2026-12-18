package io.github.stoicmonkie.campuswari.config;

import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jwt.JWTClaimsSet;
import io.github.stoicmonkie.campuswari.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwsHeader;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** No Spring context: exercises the encoder and decoder exactly as SecurityConfig will use them. */
class JwtConfigTest {

    private final JwtConfig config = new JwtConfig();

    private ECKey key;
    private JwtEncoder encoder;
    private JwtDecoder decoder;

    @BeforeEach
    void setUp() {
        key = TestFixtures.signingKey();
        encoder = config.jwtEncoder(key);
        decoder = config.jwtDecoder(key, TestFixtures.appProperties(), Clock.systemUTC());
    }

    private String issue(String subject, Instant issuedAt, Instant expiresAt) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(TestFixtures.ISSUER)
                .subject(subject)
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim("role", "STUDENT")
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.ES256).build(), claims))
                .getTokenValue();
    }

    private void assertRejected(String token) {
        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void acceptsATokenItIssued() {
        String subject = UUID.randomUUID().toString();
        Instant now = Instant.now();

        Jwt jwt = decoder.decode(issue(subject, now, now.plus(Duration.ofMinutes(15))));

        assertThat(jwt.getSubject()).isEqualTo(subject);
        assertThat(jwt.<String>getClaim("role")).isEqualTo("STUDENT");
        assertThat(jwt.getId()).isNotBlank();
    }

    @Test
    void rejectsExpiredTokens() {
        Instant now = Instant.now();

        assertRejected(issue("u", now.minus(Duration.ofHours(2)), now.minus(Duration.ofHours(1))));
    }

    @Test
    void toleratesSmallClockSkewButNotLargeDrift() {
        Instant now = Instant.now();

        // expired 10 s ago: inside the 30 s tolerance
        decoder.decode(issue("u", now.minusSeconds(60), now.minusSeconds(10)));
        // expired 5 minutes ago: outside it
        assertRejected(issue("u", now.minusSeconds(900), now.minusSeconds(300)));
    }

    @Test
    void rejectsTokensSignedWithAnotherKey() {
        JwtEncoder attacker = config.jwtEncoder(TestFixtures.signingKey());
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(TestFixtures.ISSUER).subject("u").id("j")
                .issuedAt(now).expiresAt(now.plusSeconds(600)).build();
        String forged = attacker.encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.ES256).build(), claims)).getTokenValue();

        assertRejected(forged);
    }

    @Test
    void rejectsHs256TokensSignedWithThePublicKeyAsSecret() throws Exception {
        String forged = TestFixtures.forgeHs256(key.toPublicJWK().toECPublicKey().getEncoded(), TestFixtures.validClaims());

        assertRejected(forged);
    }

    @Test
    void rejectsUnsignedTokens() {
        assertRejected(TestFixtures.unsigned(TestFixtures.validClaims()));
    }

    @Test
    void rejectsTamperedPayloads() {
        String token = issue("u", Instant.now(), Instant.now().plusSeconds(600));
        String[] parts = token.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        String tampered = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.replace("STUDENT", "ADMIN").getBytes(StandardCharsets.UTF_8));

        assertThat(payload).contains("STUDENT");
        assertRejected(parts[0] + "." + tampered + "." + parts[2]);
    }

    @Test
    void rejectsWrongIssuer() {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer("someone-else").subject("u").jwtID("j")
                .expirationTime(Date.from(Instant.now().plusSeconds(600))).build();

        assertRejected(TestFixtures.signEs256(key, claims));
    }

    @Test
    void rejectsTokensWithoutExpiry() {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(TestFixtures.ISSUER).subject("u").jwtID("j").build();

        assertRejected(TestFixtures.signEs256(key, claims));
    }

    @Test
    void rejectsTokensWithoutSubjectOrId() {
        Date exp = Date.from(Instant.now().plusSeconds(600));

        assertRejected(TestFixtures.signEs256(key, new JWTClaimsSet.Builder()
                .issuer(TestFixtures.ISSUER).jwtID("j").expirationTime(exp).build()));
        assertRejected(TestFixtures.signEs256(key, new JWTClaimsSet.Builder()
                .issuer(TestFixtures.ISSUER).subject("u").expirationTime(exp).build()));
    }

    @Test
    void rejectsGarbage() {
        assertRejected("not.a.jwt");
        assertRejected("");
    }
}
