package io.github.stoicmonkie.campuswari.support;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import org.springframework.core.io.ByteArrayResource;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/** Keys, tokens and settings for tests. Nothing here touches the real secrets/ folder. */
public final class TestFixtures {

    public static final String ISSUER = "campuswari";

    private TestFixtures() {
    }

    // ---- keys ----

    public static KeyPair keyPair(String curveName) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec(curveName));
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static KeyPair p256() {
        return keyPair("secp256r1");
    }

    public static ECKey jwk(KeyPair pair) {
        try {
            return new ECKey.Builder(Curve.P_256, (ECPublicKey) pair.getPublic())
                    .privateKey((ECPrivateKey) pair.getPrivate())
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.ES256)
                    .keyIDFromThumbprint()
                    .build();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    public static ECKey signingKey() {
        return jwk(p256());
    }

    public static String pem(String label, byte[] der) {
        String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
        return "-----BEGIN " + label + "-----\n" + body + "\n-----END " + label + "-----\n";
    }

    public static String privatePem(KeyPair pair) {
        return pem("PRIVATE KEY", pair.getPrivate().getEncoded());   // PKCS#8
    }

    public static String publicPem(KeyPair pair) {
        return pem("PUBLIC KEY", pair.getPublic().getEncoded());     // X.509 SubjectPublicKeyInfo
    }

    public static ByteArrayResource resource(String content, String description) {
        return new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8), description);
    }

    // ---- settings ----

    public static AppProperties appProperties(List<String> corsOrigins) {
        KeyPair unused = p256();
        return new AppProperties(
                new AppProperties.Security(
                        new AppProperties.Jwt(ISSUER, "ES256", Duration.ofMinutes(15), Duration.ofDays(14),
                                resource(privatePem(unused), "test-private"), resource(publicPem(unused), "test-public")),
                        new AppProperties.Login(5, Duration.ofMinutes(15)),
                        new AppProperties.Password(10, 128),
                        new AppProperties.Cors(corsOrigins)),
                new AppProperties.Auth(List.of("example.edu"), Duration.ofHours(24), Duration.ofMinutes(30)));
    }

    public static AppProperties appProperties() {
        return appProperties(List.of("https://app.example.edu"));
    }

    // ---- hand-made tokens (for forging and abuse tests) ----

    public static JWTClaimsSet claims(String subject, String role, Instant issuedAt, Instant expiresAt) {
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(subject)
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(issuedAt))
                .expirationTime(Date.from(expiresAt))
                .claim("role", role)
                .build();
    }

    public static JWTClaimsSet validClaims() {
        Instant now = Instant.now();
        return claims(UUID.randomUUID().toString(), "STUDENT", now, now.plus(Duration.ofMinutes(10)));
    }

    /** A properly signed ES256 token, built directly with Nimbus so tests can omit or alter claims. */
    public static String signEs256(ECKey key, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.getKeyID()).build(), claims);
            jwt.sign(new ECDSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Algorithm-confusion attack: an HS256 token "signed" using the public key bytes as the secret. */
    public static String forgeHs256(byte[] secret, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(secret));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code alg: none} token. */
    public static String unsigned(JWTClaimsSet claims) {
        return new PlainJWT(claims).serialize();
    }
}
