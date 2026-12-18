package io.github.stoicmonkie.campuswari.exception;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.Validation;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Plain MockMvc, no Spring context: fast, and independent of security configuration. */
class GlobalExceptionHandlerTest {

    private static final MediaType PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ThrowingController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void apiExceptionBecomesProblemJsonWithStableCode() throws Exception {
        mvc.perform(get("/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.type").value("urn:campuswari:problem:not-found"))
                .andExpect(jsonPath("$.detail").value("Post not found."));
    }

    @Test
    void rateLimitSendsRetryAfterHeader() throws Exception {
        mvc.perform(get("/rate-limited"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "30"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    void bodyValidationListsFieldsButNeverEchoesSubmittedValues() throws Exception {
        String secret = "this-value-is-way-too-long";

        String response = mvc.perform(post("/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"note\":\"" + secret + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[?(@.field=='name')]").exists())
                .andExpect(jsonPath("$.errors[?(@.field=='note')]").exists())
                .andReturn().getResponse().getContentAsString();

        assertThat(response).doesNotContain(secret);
    }

    @Test
    void constraintViolationBecomesValidationProblem() throws Exception {
        mvc.perform(get("/constraint"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("name"));
    }

    @Test
    void malformedJsonGetsGenericMessage() throws Exception {
        String response = mvc.perform(post("/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": oops"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"))
                .andReturn().getResponse().getContentAsString();

        assertThat(response).doesNotContain("oops").doesNotContain("Unrecognized").doesNotContain("Jackson");
    }

    @Test
    void unexpectedExceptionIsGenericWithErrorIdAndLeaksNothing() throws Exception {
        String response = mvc.perform(get("/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.errorId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        assertThat(response)
                .doesNotContain("hunter2")
                .doesNotContain("jdbc:")
                .doesNotContain("RuntimeException")
                .doesNotContain("at io.github");
    }

    @Test
    void accessDeniedIs403() throws Exception {
        mvc.perform(get("/denied"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void authenticationFailureIs401WithBearerChallenge() throws Exception {
        mvc.perform(get("/unauthenticated"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void unknownRouteIs404() throws Exception {
        mvc.perform(get("/does-not-exist"))
                .andExpect(status().isNotFound());
    }

    // ---- test fixtures ----

    record Body(@NotBlank String name, @Size(max = 5) String note) {
    }

    @RestController
    static class ThrowingController {

        @GetMapping("/not-found")
        String notFound() {
            throw new NotFoundException("Post not found.");
        }

        @GetMapping("/rate-limited")
        String rateLimited() {
            throw new TooManyRequestsException(Duration.ofSeconds(30));
        }

        @PostMapping("/validate")
        String validate(@Valid @RequestBody Body body) {
            return "ok";
        }

        @GetMapping("/constraint")
        String constraint() {
            Set<ConstraintViolation<Body>> violations = Validation.buildDefaultValidatorFactory()
                    .getValidator().validate(new Body("", null));
            throw new ConstraintViolationException(violations);
        }

        @GetMapping("/boom")
        String boom() {
            throw new RuntimeException("connection failed: jdbc:postgresql://db password=hunter2");
        }

        @GetMapping("/denied")
        String denied() {
            throw new AccessDeniedException("internal reason");
        }

        @GetMapping("/unauthenticated")
        String unauthenticated() {
            throw new BadCredentialsException("internal reason");
        }
    }
}
