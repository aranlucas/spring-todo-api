package com.aranlucas.todo.todo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TodosHttpIntegrationTests.LocalTestConfiguration.class)
class TodosHttpIntegrationTests {

    private static final String OWNER = "owner@example.test";
    private static final String OTHER = "other@example.test";
    private static final ThreadLocal<CountDownLatch> pendingDeletes = new ThreadLocal<>();

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TodoRepository repository;
    @Autowired private CacheManager cacheManager;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private StringRedisTemplate redis;
    @Autowired private TodoService service;
    @Autowired private PlatformTransactionManager transactionManager;

    @BeforeEach
    void resetTodos() {
        repository.deleteAll();
        cacheManager.getCache("todos").invalidate();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "TEST_CACHE_TYPE", matches = "redis")
    void usesTheProductionRedisCacheAndTenMinuteTtl() throws Exception {
        long id = createTodo(OWNER, "Redis serialization and expiry");
        var keys = redis.keys("todos::*");
        assertThat(keys).hasSize(1);
        assertThat(redis.getExpire(keys.iterator().next())).isBetween(590L, 600L);
        mvc.perform(get("/todos/{id}", id).with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("Redis serialization and expiry"));
    }

    @Test
    void isolatesCachedReadsAndDeletesByOwner() throws Exception {
        long id = createTodo(OWNER, "Private todo");
        cacheManager.getCache("todos").invalidate();
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        assertThat(statistics.isStatisticsEnabled()).isTrue();
        long statementsBeforeFirstRead = statistics.getPrepareStatementCount();

        mvc.perform(get("/todos/{id}", id).with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("Private todo"))
                .andExpect(jsonPath("$.email").doesNotExist());
        long statementsAfterFirstRead = statistics.getPrepareStatementCount();
        assertThat(statementsAfterFirstRead).isGreaterThan(statementsBeforeFirstRead);
        mvc.perform(get("/todos/{id}", id).with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("Private todo"));
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(statementsAfterFirstRead);

        mvc.perform(get("/todos/{id}", id).with(as(OTHER))).andExpect(status().isNotFound());
        mvc.perform(delete("/todos/{id}", id).with(as(OTHER)).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/todos/{id}", id).with(as(OWNER))).andExpect(status().isOk());
        mvc.perform(delete("/todos/{id}", id).with(as(OWNER)).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/todos/{id}", id).with(as(OWNER))).andExpect(status().isNotFound());
        mvc.perform(delete("/todos/{id}", id).with(as(OWNER)).with(csrf()))
                .andExpect(status().isNotFound());
        assertThat(repository.count()).isZero();
    }

    @Test
    void concurrentDeletesOfOneTodoReturnOneNoContentAndOneNotFound() throws Exception {
        long id = createTodo(OWNER, "Delete once");
        var ready = new CountDownLatch(2);
        Callable<Integer> deleteTodo =
                () -> {
                    pendingDeletes.set(ready);
                    try {
                        return mvc.perform(delete("/todos/{id}", id).with(as(OWNER)).with(csrf()))
                                .andReturn()
                                .getResponse()
                                .getStatus();
                    } finally {
                        pendingDeletes.remove();
                    }
                };

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(deleteTodo);
            var second = executor.submit(deleteTodo);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(204, 404);
        }
        mvc.perform(get("/todos/{id}", id).with(as(OWNER))).andExpect(status().isNotFound());
    }

    @Test
    void populatesTheOwnerCacheWhenCreatingATodo() throws Exception {
        long id = createTodo(OWNER, "Cached on creation");
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        assertThat(statistics.isStatisticsEnabled()).isTrue();
        long statementsAfterCreate = statistics.getPrepareStatementCount();

        mvc.perform(get("/todos/{id}", id).with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("Cached on creation"));
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(statementsAfterCreate);
        mvc.perform(get("/todos/{id}", id).with(as(OTHER))).andExpect(status().isNotFound());
    }

    @Test
    void listsOnlyTheOwnersTodosInStablePages() throws Exception {
        long first = createTodo(OWNER, "First");
        createTodo(OTHER, "Hidden");
        long second = createTodo(OWNER, "Second");

        mvc.perform(get("/todos").param("size", "1").with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(first))
                .andExpect(jsonPath("$.content[0].email").doesNotExist());
        mvc.perform(get("/todos").param("page", "1").param("size", "1").with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(second));
        mvc.perform(get("/todos").param("size", "1000").with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(100));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"content\":\"\"}", "{\"content\":\"   \"}"})
    void rejectsMissingOrBlankContentBeforeSaving(String body) throws Exception {
        mvc.perform(
                        post("/todos")
                                .with(as(OWNER))
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isBadRequest());
        assertThat(repository.count()).isZero();
    }

    @Test
    void enforcesContentLengthAtTheHttpInterface() throws Exception {
        mvc.perform(
                        post("/todos")
                                .with(as(OWNER))
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                new CreateTodoRequest("x".repeat(256)))))
                .andExpect(status().isBadRequest());
        assertThat(repository.count()).isZero();
        createTodo(OWNER, "x".repeat(255));
        assertThat(repository.count()).isEqualTo(1);
    }

    @Test
    void requiresLoginForTodoReads() throws Exception {
        mvc.perform(get("/todos")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/todos/42")).andExpect(status().is3xxRedirection());
    }

    @Test
    void requiresCsrfForAuthenticatedMutations() throws Exception {
        mvc.perform(
                        post("/todos")
                                .with(as(OWNER))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"content\":\"Rejected\"}"))
                .andExpect(status().isForbidden());
        assertThat(repository.count()).isZero();

        long id = createTodo(OWNER, "Keep me");
        mvc.perform(delete("/todos/{id}", id).with(as(OWNER))).andExpect(status().isForbidden());
        mvc.perform(delete("/todos/{id}", id).with(as(OWNER)).with(csrf().useInvalidToken()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/todos/{id}", id).with(as(OWNER))).andExpect(status().isOk());
    }

    @Test
    void rejectsUnknownSortProperties() throws Exception {
        mvc.perform(get("/todos").param("sort", "doesNotExist").with(as(OWNER)))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest(name = "rejectsUnusableOwnerClaims[{index}]")
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t"})
    void rejectsUnusableOwnerClaims(String email) throws Exception {
        assertOwnerClaimDenied(email);
    }

    @Test
    void rejectsOversizedOwnerClaims() throws Exception {
        assertOwnerClaimDenied("x".repeat(256));
    }

    @Test
    void persistsTheUnmodifiedOwnerClaimAtItsLengthLimit() throws Exception {
        String domain = "@Example.test";
        String owner = "A".repeat(255 - domain.length()) + domain;
        String content = "  Preserve surrounding spaces  ";

        long id = createTodo(owner, content);

        var persisted = repository.findById(id).orElseThrow();
        assertThat(persisted.getEmail()).isEqualTo(owner);
        assertThat(persisted.getContent()).isEqualTo(content);
    }

    private void assertOwnerClaimDenied(String email) throws Exception {
        var login =
                oidcLogin()
                        .idToken(token -> {
                            token.subject("subject-without-usable-email");
                            if (email != null) {
                                token.claim("email", email);
                            }
                        });
        mvc.perform(get("/todos").with(login)).andExpect(status().isForbidden());
        mvc.perform(get("/todos/42").with(login)).andExpect(status().isForbidden());
        mvc.perform(delete("/todos/42").with(login).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(
                        post("/todos")
                                .with(login)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"content\":\"Never persisted\"}"))
                .andExpect(status().isForbidden());
        assertThat(repository.count()).isZero();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "TEST_CACHE_TYPE", matches = "redis")
    void rolledBackCreationCannotBeReadFromCache() throws Exception {
        Long id =
                new TransactionTemplate(transactionManager)
                        .execute(transaction -> {
                            Todo todo = service.create("Rolled back", OWNER);
                            repository.flush();
                            transaction.setRollbackOnly();
                            return todo.getId();
                        });
        assertThat(id).isNotNull();
        assertThat(repository.findById(id)).isEmpty();
        mvc.perform(get("/todos/{id}", id).with(as(OWNER))).andExpect(status().isNotFound());
    }

    private long createTodo(String owner, String content) throws Exception {
        var response =
                mvc.perform(
                                post("/todos")
                                        .with(as(owner))
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        new CreateTodoRequest(content))))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.content").value(content))
                        .andExpect(jsonPath("$.email").doesNotExist())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        return objectMapper.readTree(response).get("id").asLong();
    }

    private static RequestPostProcessor as(String email) {
        return oidcLogin().idToken(token -> token.subject(email).claim("email", email));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class LocalTestConfiguration {
        // Hold both requests just before their writes, after any preliminary reads.
        @Bean
        HibernatePropertiesCustomizer synchronizeDeletes() {
            StatementInspector inspector =
                    sql -> {
                        var ready = pendingDeletes.get();
                        if (ready != null && sql.startsWith("delete from todos")) {
                            ready.countDown();
                            try {
                                assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException(e);
                            }
                        }
                        return sql;
                    };
            return properties ->
                    properties.put("hibernate.session_factory.statement_inspector", inspector);
        }

        @Bean
        ClientRegistrationRepository clientRegistrationRepository() {
            return new InMemoryClientRegistrationRepository(
                    ClientRegistration.withRegistrationId("auth0")
                            .clientId("local-test-client")
                            .clientSecret("local-test-secret")
                            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                            .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                            .scope("openid", "profile", "email")
                            .authorizationUri("http://auth0.invalid/authorize")
                            .tokenUri("http://auth0.invalid/token")
                            .jwkSetUri("http://auth0.invalid/jwks")
                            .userInfoUri("http://auth0.invalid/userinfo")
                            .userNameAttributeName("sub")
                            .build());
        }
    }
}
