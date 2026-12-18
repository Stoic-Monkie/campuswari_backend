package io.github.stoicmonkie.campuswari.config;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.KeyUse;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Loads the ES256 (ECDSA over P-256) signing key pair from PEM files and refuses to start
 * if anything about them is wrong.
 *
 * <p>Accepted formats, as produced by {@code openssl}:
 * <ul>
 *   <li>private key: PKCS#8, {@code -----BEGIN PRIVATE KEY-----}</li>
 *   <li>public key: X.509 SubjectPublicKeyInfo, {@code -----BEGIN PUBLIC KEY-----}</li>
 * </ul>
 *
 * <p>Startup checks: both keys are EC keys on P-256, and they are a matching pair (a test signature
 * made with the private key verifies with the public key). Error messages name the file but never
 * print key material.
 */
public final class JwtKeyProvider {

    private static final ECParameterSpec P256 = p256();

    private JwtKeyProvider() {
    }

    public static ECKey load(Resource privateKeyPem, Resource publicKeyPem) {
        ECPrivateKey privateKey = readPrivateKey(privateKeyPem);
        ECPublicKey publicKey = readPublicKey(publicKeyPem);

        requireP256(privateKey.getParams(), privateKeyPem);
        requireP256(publicKey.getParams(), publicKeyPem);
        requireMatchingPair(privateKey, publicKey);

        try {
            return new ECKey.Builder(Curve.P_256, publicKey)
                    .privateKey(privateKey)
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.ES256)
                    .keyIDFromThumbprint()   // kid = RFC 7638 thumbprint: stable, and ready for key rotation
                    .build();
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not build a JWK from the configured JWT keys", e);
        }
    }

    // ---- reading ----

    private static ECPrivateKey readPrivateKey(Resource resource) {
        String pem = read(resource);
        if (pem.contains("BEGIN EC PRIVATE KEY")) {
            throw new IllegalStateException(resource.getDescription() + " is in SEC1 format. Convert it with: "
                    + "openssl pkcs8 -topk8 -nocrypt -in <old.pem> -out <new.pem>");
        }
        if (pem.contains("BEGIN ENCRYPTED PRIVATE KEY")) {
            throw new IllegalStateException(resource.getDescription() + " is encrypted; "
                    + "encrypted private keys are not supported");
        }
        byte[] der = decodePem(pem, "PRIVATE KEY", resource);
        try {
            PrivateKey key = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(der));
            if (key instanceof ECPrivateKey ecKey) {
                return ecKey;
            }
            throw new IllegalStateException(resource.getDescription() + " is not an EC private key");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(resource.getDescription() + " is not a valid EC private key (PKCS#8)", e);
        }
    }

    private static ECPublicKey readPublicKey(Resource resource) {
        byte[] der = decodePem(read(resource), "PUBLIC KEY", resource);
        try {
            PublicKey key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(der));
            if (key instanceof ECPublicKey ecKey) {
                return ecKey;
            }
            throw new IllegalStateException(resource.getDescription() + " is not an EC public key");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(resource.getDescription() + " is not a valid EC public key (X.509)", e);
        }
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read JWT key file " + resource.getDescription(), e);
        }
    }

    private static byte[] decodePem(String pem, String label, Resource resource) {
        String begin = "-----BEGIN " + label + "-----";
        String end = "-----END " + label + "-----";
        int start = pem.indexOf(begin);
        int stop = pem.indexOf(end);
        if (start < 0 || stop < start) {
            throw new IllegalStateException(resource.getDescription() + " does not contain a PEM '" + label + "' block");
        }
        String base64 = pem.substring(start + begin.length(), stop).replaceAll("\\s", "");
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(resource.getDescription() + " contains invalid Base64", e);
        }
    }

    // ---- validation ----

    private static void requireP256(ECParameterSpec params, Resource resource) {
        if (!P256.getOrder().equals(params.getOrder()) || !P256.getCurve().equals(params.getCurve())) {
            throw new IllegalStateException(resource.getDescription() + " is not on curve P-256 (secp256r1), "
                    + "which ES256 requires");
        }
    }

    private static void requireMatchingPair(ECPrivateKey privateKey, ECPublicKey publicKey) {
        try {
            byte[] challenge = new byte[32];
            new SecureRandom().nextBytes(challenge);

            Signature signer = Signature.getInstance("SHA256withECDSA");
            signer.initSign(privateKey);
            signer.update(challenge);
            byte[] signature = signer.sign();

            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(publicKey);
            verifier.update(challenge);
            if (!verifier.verify(signature)) {
                throw new IllegalStateException("The configured JWT private key and public key do not belong together");
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not verify the JWT key pair", e);
        }
    }

    private static ECParameterSpec p256() {
        try {
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            return parameters.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("This JVM does not support secp256r1", e);
        }
    }
}
