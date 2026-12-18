package io.github.stoicmonkie.campuswari.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Like {@link IntegrationTest}, but <b>without</b> the automatic rollback: what a test writes is really
 * committed, so several threads (each with its own database connection and transaction) can see it
 * and compete for it. That is the only way to test races.
 *
 * <p>The price: the test must remove everything it created, or it would leak into other tests (some of
 * them count every row in a table). Use {@link ApiTestKit#deleteCreatedUsers()} in an {@code @AfterEach}.
 *
 * <p><b>Keep this in sync with {@link IntegrationTest}</b> (same configuration, minus
 * {@code @Transactional}). With identical settings both share one cached application context, so
 * this costs no extra startup time.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest
@Import(TestMailConfig.class)
@TestPropertySource(properties = {"app.mail.mode=log", "app.mail.async=false"})
public @interface CommittingIntegrationTest {
}
