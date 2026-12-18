package io.github.stoicmonkie.campuswari.config;

import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Describes the API for frontend tooling (typed clients). Exists only with the {@code openapi} profile, so a
 * normal run, and above all production, neither builds nor serves the description.
 *
 * <p>What it adds on top of what springdoc reads from the controllers and DTOs:
 * <ul>
 *   <li>the bearer-token scheme, applied to everything except the public endpoints of {@link SecurityConfig},</li>
 *   <li>the one error body every failure uses ({@code Problem}), with the full list of error codes taken from
 *       {@link ErrorCode} itself so the two can never drift apart.</li>
 * </ul>
 *
 * <p>The {@code Problem} and {@code FieldProblem} schemas are registered in the customizer, not on the
 * {@link OpenAPI} bean: springdoc rebuilds {@code components.schemas} from the scanned code, so schemas declared
 * on the bean are dropped, while the customizer runs on the final document.
 */
@Configuration(proxyBeanMethods = false)
@Profile("openapi")
class OpenApiConfig {

    static final String BEARER = "bearerAuth";
    static final String PROBLEM = "Problem";
    static final String FIELD_PROBLEM = "FieldProblem";

    @Bean
    OpenAPI campusWariOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("CampusWari API")
                        .version("0.0.1")
                        .description("Campus social platform. Authenticate with `Authorization: Bearer <access token>`. "
                                + "Errors are `application/problem+json` (see the Problem schema); 429 carries `Retry-After`."))
                .components(new Components()
                        .addSecuritySchemes(BEARER, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }

    /**
     * Adds the shared error schemas to the final document, marks the public endpoints as needing no token
     * and gives every operation the shared error response.
     */
    @Bean
    OpenApiCustomizer campusWariCustomizer() {
        Set<String> publicPaths = new LinkedHashSet<>(Arrays.asList(SecurityConfig.PUBLIC_POST_ENDPOINTS));
        return openApi -> {
            Components components = openApi.getComponents();
            if (components == null) {
                components = new Components();
                openApi.setComponents(components);
            }
            components.addSchemas(FIELD_PROBLEM, fieldProblemSchema());
            components.addSchemas(PROBLEM, problemSchema());

            if (openApi.getPaths() == null) {
                return;
            }
            openApi.getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) -> {
                if (method == io.swagger.v3.oas.models.PathItem.HttpMethod.POST && publicPaths.contains(path)) {
                    operation.setSecurity(new ArrayList<>());   // an empty list means "no authentication"
                }
                ApiResponses responses = operation.getResponses();
                if (responses == null) {
                    responses = new ApiResponses();
                    operation.setResponses(responses);
                }
                if (!responses.containsKey("default")) {
                    responses.addApiResponse("default", new ApiResponse()
                            .description("Any error")
                            .content(new Content().addMediaType("application/problem+json",
                                    new MediaType().schema(new Schema<>().$ref("#/components/schemas/" + PROBLEM)))));
                }
            }));
        };
    }

    private static Schema<?> fieldProblemSchema() {
        return new ObjectSchema()
                .description("One invalid field. Never contains the rejected value.")
                .addProperty("field", new StringSchema())
                .addProperty("message", new StringSchema());
    }

    private static Schema<?> problemSchema() {
        return new ObjectSchema()
                .description("Every error response (RFC 9457, application/problem+json). Branch on `code`, never on `detail`.")
                .addProperty("type", new StringSchema())
                .addProperty("title", new StringSchema())
                .addProperty("status", new IntegerSchema())
                .addProperty("detail", new StringSchema())
                .addProperty("instance", new StringSchema())
                .addProperty("code", new StringSchema()._enum(errorCodes()))
                .addProperty("errors", new ArraySchema().items(new Schema<>().$ref("#/components/schemas/" + FIELD_PROBLEM))
                        .description("Only with VALIDATION_FAILED: the invalid fields."))
                .addProperty("errorId", new StringSchema().description("Only with INTERNAL_ERROR: quote it to support."));
    }

    private static List<String> errorCodes() {
        Set<String> codes = new LinkedHashSet<>();
        for (ErrorCode code : ErrorCode.values()) {
            codes.add(String.valueOf(code.code()));
        }
        codes.add("PAYLOAD_TOO_LARGE");   // written by the body size filter, which has no ErrorCode entry
        return new ArrayList<>(codes);
    }

}
