package io.github.stoicmonkie.campuswari.config;

import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The API description, generated from the real controllers with the {@code openapi} profile. Also saves the
 * description to {@code target/openapi/openapi.json}; {@code scripts/export-openapi.sh} copies it to
 * {@code docs/frontend/} for generating a typed client.
 */
@IntegrationTest
@ActiveProfiles("openapi")
class OpenApiSpecIntegrationTest {

    private static final Configuration LENIENT = Configuration.builder().options(Option.DEFAULT_PATH_LEAF_TO_NULL).build();

    @Autowired
    private WebApplicationContext context;

    private String body;
    private DocumentContext spec;     // missing leaves read as null
    private DocumentContext strict;   // missing paths throw; wildcard queries skip what is not there

    @BeforeEach
    void fetchSpec() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        body = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        spec = JsonPath.using(LENIENT).parse(body);
        strict = JsonPath.parse(body);
    }

    @Test
    void theDescriptionIsServedWithoutATokenAndSavedForTooling() throws Exception {
        assertThat((String) spec.read("$.info.title")).isEqualTo("CampusWari API");
        assertThat((Object) spec.read("$.openapi")).isNotNull();

        Path out = Path.of("target", "openapi", "openapi.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, body, StandardCharsets.UTF_8);
        assertThat(out).exists();
    }

    @Test
    void onlyGetIsAllowedOnTheDescription() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();

        mvc.perform(post("/v3/api-docs")).andExpect(status().is4xxClientError());
    }

    @Test
    void itDescribesTheEndpointsTheFrontendUses() {
        Map<String, Object> paths = spec.read("$.paths", Map.class);

        assertThat(paths.keySet()).contains(
                "/api/auth/register", "/api/auth/login", "/api/auth/refresh", "/api/auth/logout",
                "/api/auth/verify-email", "/api/auth/resend-verification", "/api/auth/forgot-password",
                "/api/auth/reset-password", "/api/posts", "/api/users/me", "/api/users/me/blocks",
                "/api/uploads", "/api/uploads/{id}/complete", "/api/reports", "/api/admin/reports");
    }

    @Test
    void everythingNeedsTheBearerTokenExceptThePublicEndpoints() {
        assertThat((String) spec.read("$.components.securitySchemes.bearerAuth.scheme")).isEqualTo("bearer");
        assertThat((Object) spec.read("$.security[0].bearerAuth")).isNotNull();

        for (String path : SecurityConfig.PUBLIC_POST_ENDPOINTS) {
            List<?> security = spec.read("$.paths['" + path + "'].post.security", List.class);
            assertThat(security).as(path).isNotNull().isEmpty();
        }
        // a protected operation says nothing itself, so it inherits the global requirement
        assertThat((Object) spec.read("$.paths['/api/posts'].post.security")).isNull();
        assertThat((Object) spec.read("$.paths['/api/uploads'].post.security")).isNull();
    }

    @Test
    void everyOperationHasTheSharedErrorResponse() {
        List<String> refs = strict.read("$.paths.*.*.responses.default.content['application/problem+json'].schema['$ref']", List.class);
        List<?> operationsWithResponses = strict.read("$.paths.*.*.responses", List.class);

        assertThat(refs).isNotEmpty().hasSameSizeAs(operationsWithResponses).containsOnly("#/components/schemas/Problem");
    }

    @Test
    void theErrorCodesAreExactlyThoseTheApiCanReturn() {
        List<String> described = spec.read("$.components.schemas.Problem.properties.code.enum", List.class);
        Set<String> expected = new LinkedHashSet<>();
        for (ErrorCode code : ErrorCode.values()) {
            expected.add(String.valueOf(code.code()));
        }
        expected.add("PAYLOAD_TOO_LARGE");

        assertThat(described).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(described).contains("VALIDATION_FAILED", "RATE_LIMITED", "EMAIL_NOT_VERIFIED", "INVALID_CURSOR");
        assertThat((Object) spec.read("$.components.schemas.Problem.properties.errors")).isNotNull();
        assertThat((Object) spec.read("$.components.schemas.FieldProblem.properties.field")).isNotNull();
    }

    @Test
    void theRequestAndResponseShapesCarryTheNewFields() {
        assertThat((Object) spec.read("$.components.schemas.CreatePostRequest.properties.content")).isNotNull();
        assertThat((Object) spec.read("$.components.schemas.CreatePostRequest.properties.imageUploadId")).isNotNull();
        assertThat((Object) spec.read("$.components.schemas.UpdateProfileRequest.properties.avatarUploadId")).isNotNull();
        assertThat((Object) spec.read("$.components.schemas.CreateUploadRequest.properties.purpose")).isNotNull();
        assertThat((Object) spec.read("$.components.schemas.CreateUploadRequest.properties.contentType")).isNotNull();
        assertThat((Object) spec.read("$.components.schemas.CreateUploadRequest.properties.size")).isNotNull();
        assertThat((Object) spec.read("$.components.schemas.PostResponse.properties.imageUrl")).isNotNull();
        assertThat((Object) spec.read("$.components.schemas.UploadResponse.properties.url")).isNotNull();
    }

    @Test
    void internalsDoNotLeakIntoTheDescription() {
        String lower = body.toLowerCase();

        assertThat(lower).doesNotContain("passwordhash").doesNotContain("password_hash");
        // framework arguments that are not part of the request
        List<?> hidden = strict.read("$..parameters[?(@.name=='jwt' || @.name=='http' || @.name=='principal')]", List.class);
        assertThat(hidden).isEmpty();
        assertThat(strict.<List<Object>>read("$..parameters[?(@.in=='header' && @.name=='Authorization')]")).isEmpty();
    }
}
