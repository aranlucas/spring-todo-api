package com.aranlucas.todo.todo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.persistence.EntityManagerFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TodosHttpIntegrationTests.LocalTestConfiguration.class)
class TodosHttpIntegrationTests {

    private static final String OWNER = "owner-sub";
    private static final String OTHER = "other-sub";
    private static final ThreadLocal<CountDownLatch> pendingDeletes = new ThreadLocal<>();
    private static final ThreadLocal<Runnable> beforeUpdate = new ThreadLocal<>();

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TodoRepository repository;
    @Autowired private CacheManager cacheManager;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private StringRedisTemplate redis;
    @Autowired private TodoService service;
    @Autowired private PlatformTransactionManager transactionManager;

    @Autowired(required = false)
    private PostgreSQLContainer postgres;

    @BeforeEach
    void resetTodos() {
        repository.deleteAll();
        cacheManager.getCache("todosBySub").invalidate();
    }

    @Test
    @EnabledIfSystemProperty(named = "spring.cache.type", matches = "redis")
    void usesTheProductionRedisCacheAndTenMinuteTtl() throws Exception {
        long id = createTodo(OWNER, "Redis serialization and expiry");
        var keys = redis.keys("todosBySub::*");
        assertThat(keys).hasSize(1);
        assertThat(redis.getExpire(keys.iterator().next())).isBetween(590L, 600L);
        mvc.perform(get("/todos/{id}", id).with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("Redis serialization and expiry"));
    }

    @Test
    @EnabledIfSystemProperty(named = "spring.cache.type", matches = "redis")
    void healthAnswersWhenTheDatabaseGoesSilent() throws Exception {
        var docker = postgres.getDockerClient();
        docker.pauseContainerCmd(postgres.getContainerId()).exec();
        try {
            assertTimeoutPreemptively(
                    Duration.ofSeconds(30),
                    () ->
                            mvc.perform(get("/actuator/health"))
                                    .andExpect(status().isServiceUnavailable()));
        } finally {
            docker.unpauseContainerCmd(postgres.getContainerId()).exec();
        }
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void completesAndReopensWithoutChangingTextOrServingStaleReads() throws Exception {
        long id = createTodo(OWNER, "Keep this text");
        for (boolean completed : List.of(true, true, false)) {
            mvc.perform(completion(id, OWNER, "{\"completed\":" + completed + "}").with(csrf()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(id))
                    .andExpect(jsonPath("$.content").value("Keep this text"))
                    .andExpect(jsonPath("$.completed").value(completed));
            mvc.perform(get("/todos/{id}", id).with(as(OWNER)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.completed").value(completed));
            mvc.perform(get("/todos").with(as(OWNER)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content[0].completed").value(completed));
        }
    }

    @Test
    void hidesOtherOwnersTodosAndMissingIdsOnUpdate() throws Exception {
        long id = createTodo(OWNER, "Private");
        for (long target : List.of(id, -1L)) {
            mvc.perform(completion(target, OTHER, "{\"completed\":true}").with(csrf()))
                    .andExpect(status().isNotFound());
        }
        assertThat(repository.findById(id).orElseThrow().isCompleted()).isFalse();
    }

    @Test
    void requiresExplicitCompletionState() throws Exception {
        long id = createTodo(OWNER, "Specify state");
        for (String body : List.of("{}", "{\"completed\":null}")) {
            mvc.perform(completion(id, OWNER, body).with(csrf()))
                    .andExpect(status().isBadRequest());
        }
    }

    private MockHttpServletRequestBuilder completion(long id, String owner, String body) {
        return patch("/todos/{id}", id)
                .with(as(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    @Test
    void migratesExistingTodosAsIncomplete(@Autowired DataSource dataSource) {
        var migration = Flyway.configure().dataSource(dataSource).schemas("upgrade_test");
        migration.target("2").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update(
                "insert into \"upgrade_test\".todos (id, content, owner_sub) values (1, 'Keep me', 'owner')");
        migration.target("3").load().migrate();
        assertThat(
                        jdbc.queryForObject(
                                "select completed from \"upgrade_test\".todos where id = 1 and content = 'Keep me' and owner_sub = 'owner'",
                                Boolean.class))
                .isFalse();
    }

    @Test
    void isolatesCachedReadsAndDeletesByOwner() throws Exception {
        long id = createTodo(OWNER, "Private todo");
        cacheManager.getCache("todosBySub").invalidate();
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

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void updatingATodoThatAnotherRequestJustDeletedReturnsNotFound(boolean completed)
            throws Exception {
        long id = createTodo(OWNER, "Delete before the update");
        var deleted = new AtomicBoolean();
        beforeUpdate.set(() -> {
            onAnotherThread(() -> service.deleteById(id, OWNER));
            deleted.set(true);
        });
        try {
            mvc.perform(completion(id, OWNER, "{\"completed\":" + completed + "}").with(csrf()))
                    .andExpect(status().isNotFound());
        } finally {
            beforeUpdate.remove();
        }
        assertThat(deleted).isTrue();
        mvc.perform(get("/todos/{id}", id).with(as(OWNER))).andExpect(status().isNotFound());
    }

    @Test
    @EnabledIfSystemProperty(named = "spring.cache.type", matches = "redis")
    void overlappingUpdatesLeaveTheLastCommittedStateReadable() throws Exception {
        long id = createTodo(OWNER, "Complete, then reopen");
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(transaction -> {
                    // Runs after this commit, before the first update touches the cache.
                    TransactionSynchronizationManager.registerSynchronization(
                            new TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    onAnotherThread(() -> service.setCompleted(id, OWNER, false));
                                }
                            });
                    service.setCompleted(id, OWNER, true);
                });

        assertThat(repository.findById(id).orElseThrow().isCompleted()).isFalse();
        mvc.perform(get("/todos/{id}", id).with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(false));
    }

    private static void onAnotherThread(Runnable work) {
        CompletableFuture.runAsync(work).orTimeout(10, TimeUnit.SECONDS).join();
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
                .andExpect(jsonPath("$.last").value(false))
                .andExpect(jsonPath("$.totalElements").doesNotExist())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(first))
                .andExpect(jsonPath("$.content[0].email").doesNotExist());
        mvc.perform(get("/todos").param("page", "1").param("size", "1").with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.last").value(true))
                .andExpect(jsonPath("$.content[0].id").value(second));
        mvc.perform(get("/todos").param("size", "1000").with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(100));
    }

    @Test
    void pagesThroughTiedSortValuesWithoutRepeatingOrSkippingTodos() throws Exception {
        var created = new ArrayList<Long>();
        for (int i = 0; i < 60; i++) created.add(createTodo(OWNER, "Todo " + i));

        var listed = new ArrayList<Long>();
        for (int page = 0; page < 6; page++) {
            var response =
                    mvc.perform(
                                    get("/todos")
                                            .param("sort", "completed")
                                            .param("size", "10")
                                            .param("page", String.valueOf(page))
                                            .with(as(OWNER)))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
            for (var todo : objectMapper.readTree(response).get("content")) {
                listed.add(todo.get("id").asLong());
            }
        }
        assertThat(listed).containsExactlyInAnyOrderElementsOf(created);
    }

    @Test
    void sortsByContentInTheRequestedDirectionIgnoringCase() throws Exception {
        for (String content : List.of("b", "C", "a")) createTodo(OWNER, content);
        mvc.perform(get("/todos").param("sort", "content,desc,ignorecase").with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].content").value("C"))
                .andExpect(jsonPath("$.content[1].content").value("b"))
                .andExpect(jsonPath("$.content[2].content").value("a"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"content\":\"\"}",
                "{\"content\":\"   \"}",
                "{\"content\":\"PostgreSQL cannot store \\u0000\"}"
            })
    void rejectsUnusableContentBeforeSaving(String body) throws Exception {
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
        mvc.perform(completion(id, OWNER, "{\"completed\":true}"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/todos/{id}", id).with(as(OWNER))).andExpect(status().isForbidden());
        mvc.perform(delete("/todos/{id}", id).with(as(OWNER)).with(csrf().useInvalidToken()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/todos/{id}", id).with(as(OWNER))).andExpect(status().isOk());
    }

    @Test
    void rejectsOffsetsBeyondTheJpaLimit() throws Exception {
        mvc.perform(get("/todos").param("page", "1073741824").param("size", "2").with(as(OWNER)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void acceptsTheLargestJpaOffset() throws Exception {
        mvc.perform(get("/todos").param("page", "2147483647").param("size", "1").with(as(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.number").value(Integer.MAX_VALUE))
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.last").value(true));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"doesNotExist", "class", "id;x", "id,ignorecase", "completed,ignorecase"})
    void rejectsUnusableSorts(String sort) throws Exception {
        mvc.perform(get("/todos").param("sort", sort).with(as(OWNER)))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t"})
    void rejectsUnusableOwnerClaims(String sub) throws Exception {
        assertOwnerClaimDenied(sub);
    }

    @Test
    void rejectsUnlistedSubjectEvenWithOwnerEmail() throws Exception {
        assertOwnerClaimDenied("outsider");
    }

    @Test
    void rejectsOversizedOwnerClaims() throws Exception {
        assertOwnerClaimDenied("x".repeat(256));
    }

    @Test
    void persistsTheUnmodifiedOwnerClaimAtItsLengthLimit() throws Exception {
        String owner = "A".repeat(255);
        String content = "  Preserve surrounding spaces  ";

        long id = createTodo(owner, content);

        var persisted = repository.findById(id).orElseThrow();
        assertThat(persisted.getOwnerSub()).isEqualTo(owner);
        assertThat(persisted.getContent()).isEqualTo(content);
    }

    private void assertOwnerClaimDenied(String sub) throws Exception {
        var token = OidcIdToken.withTokenValue("test").claim("email", OWNER);
        if (sub != null) token.subject(sub);
        var login =
                oidcLogin()
                        .oidcUser(new DefaultOidcUser(java.util.List.of(), token.build(), "email"));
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
    @EnabledIfSystemProperty(named = "spring.cache.type", matches = "redis")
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
                        .andExpect(jsonPath("$.completed").value(false))
                        .andExpect(jsonPath("$.content").value(content))
                        .andExpect(jsonPath("$.email").doesNotExist())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        return objectMapper.readTree(response).get("id").asLong();
    }

    private static RequestPostProcessor as(String sub) {
        return oidcLogin().idToken(token -> token.subject(sub).claim("email", "same@example.test"));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class LocalTestConfiguration {
        @Bean
        @ConditionalOnProperty(name = "spring.cache.type", havingValue = "redis")
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:17");
        }

        @Bean
        @ConditionalOnProperty(name = "spring.cache.type", havingValue = "redis")
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7").withExposedPorts(6379);
        }

        // Hold both requests just before their writes, after any preliminary reads.
        @Bean
        HibernatePropertiesCustomizer synchronizeDeletes() {
            StatementInspector inspector =
                    sql -> {
                        var update = beforeUpdate.get();
                        if (update != null && sql.startsWith("update todos")) {
                            beforeUpdate.remove();
                            update.run();
                        }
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
    }
}
