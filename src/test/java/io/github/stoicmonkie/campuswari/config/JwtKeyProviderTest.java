package io.github.stoicmonkie.campuswari.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import io.github.stoicmonkie.campuswari.support.TestFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;

import java.security.KeyPair;
import java.security.KeyPairGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtKeyProviderTest {

    private static ByteArrayResource privateOf(KeyPair pair) {
        return TestFixtures.resource(TestFixtures.privatePem(pair), "private.pem");
    }

    private static ByteArrayResource publicOf(KeyPair pair) {
        return TestFixtures.resource(TestFixtures.publicPem(pair), "public.pem");
    }

    @Test
    void loadsAValidPair() {
        KeyPair pair = TestFixtures.p256();

        ECKey key = JwtKeyProvider.load(privateOf(pair), publicOf(pair));

        assertThat(key.getCurve()).isEqualTo(Curve.P_256);
        assertThat(key.isPrivate()).isTrue();
        assertThat(key.getAlgorithm()).isEqualTo(JWSAlgorithm.ES256);
        assertThat(key.getKeyID()).isNotBlank();
    }

    @Test
    void keyIdIsStableForTheSameKey() {
        KeyPair pair = TestFixtures.p256();

        String first = JwtKeyProvider.load(privateOf(pair), publicOf(pair)).getKeyID();
        String second = JwtKeyProvider.load(privateOf(pair), publicOf(pair)).getKeyID();

        assertThat(first).isEqualTo(second);
    }

    @Test
    void rejectsAPrivateKeyThatDoesNotMatchThePublicKey() {
        KeyPair one = TestFixtures.p256();
        KeyPair two = TestFixtures.p256();

        assertThatThrownBy(() -> JwtKeyProvider.load(privateOf(one), publicOf(two)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("do not belong together");
    }

    @Test
    void rejectsOtherCurves() {
        KeyPair p384 = TestFixtures.keyPair("secp384r1");

        assertThatThrownBy(() -> JwtKeyProvider.load(privateOf(p384), publicOf(p384)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("P-256");
    }

    @Test
    void rejectsRsaKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair rsa = generator.generateKeyPair();

        assertThatThrownBy(() -> JwtKeyProvider.load(privateOf(rsa), publicOf(rsa)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not a valid EC private key");
    }

    @Test
    void explainsHowToConvertSec1Keys() {
        KeyPair pair = TestFixtures.p256();
        var sec1 = TestFixtures.resource(
                "-----BEGIN EC PRIVATE KEY-----\nAAAA\n-----END EC PRIVATE KEY-----\n", "old.pem");

        assertThatThrownBy(() -> JwtKeyProvider.load(sec1, publicOf(pair)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SEC1")
                .hasMessageContaining("openssl pkcs8 -topk8");
    }

    @Test
    void rejectsEncryptedKeys() {
        KeyPair pair = TestFixtures.p256();
        var encrypted = TestFixtures.resource(
                "-----BEGIN ENCRYPTED PRIVATE KEY-----\nAAAA\n-----END ENCRYPTED PRIVATE KEY-----\n", "enc.pem");

        assertThatThrownBy(() -> JwtKeyProvider.load(encrypted, publicOf(pair)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("encrypted");
    }

    @Test
    void rejectsGarbageAndEmptyFiles() {
        KeyPair pair = TestFixtures.p256();

        assertThatThrownBy(() -> JwtKeyProvider.load(TestFixtures.resource("not a pem", "junk"), publicOf(pair)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> JwtKeyProvider.load(TestFixtures.resource("", "empty"), publicOf(pair)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> JwtKeyProvider.load(privateOf(pair), TestFixtures.resource("", "empty")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsSwappedFiles() {
        KeyPair pair = TestFixtures.p256();

        assertThatThrownBy(() -> JwtKeyProvider.load(publicOf(pair), privateOf(pair)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void errorMessagesNeverContainKeyMaterial() {
        KeyPair one = TestFixtures.p256();
        KeyPair two = TestFixtures.p256();
        String privateBody = TestFixtures.privatePem(one).lines().skip(1).findFirst().orElseThrow();

        assertThatThrownBy(() -> JwtKeyProvider.load(privateOf(one), publicOf(two)))
                .satisfies(e -> assertThat(String.valueOf(e.getMessage())).doesNotContain(privateBody));
    }
}
