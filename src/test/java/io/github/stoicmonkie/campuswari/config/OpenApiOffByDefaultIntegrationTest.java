package io.github.stoicmonkie.campuswari.config;

import io.github.stoicmonkie.campuswari.support.ApiTestKit;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Without the {@code openapi} profile the API description does not exist, and nothing about it is reachable. */
@IntegrationTest
class OpenApiOffByDefaultIntegrationTest {

    @Autowired
    private ApplicationContext context;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private UserRepository users;
    @Autowired
    private JwtEncoder encoder;
    @Autowired
    private AppProperties props;

    @Test
    void theDescriptionIsNotPublishedAndTheConfigurationIsNotLoaded() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup((org.springframework.web.context.WebApplicationContext) context)
                .apply(springSecurity()).build();
        ApiTestKit kit = new ApiTestKit(jdbc, users, encoder, props);

        // anonymous callers get the same 401 as for any unknown path (no hint that it is a documentation path)
        mvc.perform(get("/v3/api-docs")).andExpect(status().isUnauthorized());
        // a signed-in user gets nothing either
        mvc.perform(kit.authed(get("/v3/api-docs"), kit.verifiedUser())).andExpect(status().isNotFound());

        assertThat(context.getBeanNamesForType(OpenApiConfig.class)).isEmpty();
        assertThat(context.getBeanNamesForType(OpenApiSecurityConfig.class)).isEmpty();
    }
}
