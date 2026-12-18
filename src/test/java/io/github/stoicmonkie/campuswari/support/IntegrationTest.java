package io.github.stoicmonkie.campuswari.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a test that needs the full application and the real (test) database.
 *
 * <p>{@code @Transactional} makes Spring roll back everything a test wrote when the test ends, so
 * tests cannot affect each other and the test database stays empty. (It works with MockMvc because
 * the request runs on the same thread as the test, inside the same transaction.)
 *
 * <p>Email: the recording sender replaces the real one, and sending is synchronous, so a test can
 * assert on the email a request caused as soon as the request returns.
 *
 * <p><b>Keep this in sync with {@code CampuswariApplicationTests}:</b> if that class uses
 * {@code @ActiveProfiles("...")} or any other annotation to pick up the test database settings,
 * add the same annotation here. This is the single place to change.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest
@Import(TestMailConfig.class)
@TestPropertySource(properties = {"app.mail.mode=log", "app.mail.async=false"})
@Transactional
public @interface IntegrationTest {
}
