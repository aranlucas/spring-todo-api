package com.aranlucas.todo.security;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aranlucas.todo.todo.Todo;
import com.aranlucas.todo.todo.TodoRepository;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.address=127.0.0.1")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoginTests {
    static final String ISSUER = "https://auth.lucasarango.space/api/auth";
    static HttpServer server;
    static RSAKey key;
    static volatile String response;
    static volatile String userInfoSub;
    static final AtomicInteger userInfoCalls = new AtomicInteger();
    static final String DEV = "https://todo-dev.example.com";
    static final String CALLBACK = "/login/oauth2/code/sidequest";
    @Autowired MockMvc mvc;
    @Autowired TodoRepository todos;

    @TestConfiguration(proxyBeanMethods = false)
    static class Provider {
        @Bean
        @Primary
        ClientRegistrationRepository localProvider() throws Exception {
            key = new RSAKeyGenerator(2048).keyID("test").generate();
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(
                    "/",
                    exchange -> {
                        var authorization = exchange.getRequestHeaders().getFirst("Authorization");
                        String payload;
                        int status = 200;
                        switch (exchange.getRequestURI().getPath()) {
                            case "/jwks" -> payload = new JWKSet(key.toPublicJWK()).toString();
                            case "/token" -> {
                                var form =
                                        new String(
                                                exchange.getRequestBody().readAllBytes(),
                                                StandardCharsets.UTF_8);
                                if (!"POST".equals(exchange.getRequestMethod())
                                        || !"Basic Y2xpZW50OnNlY3JldA==".equals(authorization)
                                        || form.contains("client_secret=")
                                        || form.contains("client_id=")) {
                                    status = 401;
                                    payload = "{\"error\":\"invalid_client\"}";
                                } else payload = response;
                            }
                            case "/userinfo" -> {
                                userInfoCalls.incrementAndGet();
                                if (!"Bearer opaque".equals(authorization)) {
                                    status = 401;
                                    payload = "{\"error\":\"invalid_token\"}";
                                } else
                                    payload =
                                            """
                                            {"sub":"%s","email":"owner@example.test","name":"Test Owner","email_verified":true}
                                            """
                                                    .formatted(userInfoSub);
                            }
                            default -> {
                                status = 404;
                                payload = "{}";
                            }
                        }
                        byte[] json = payload.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(status, json.length);
                        exchange.getResponseBody().write(json);
                        exchange.close();
                    });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var real = SecurityConfig.registration("client", "secret");
            assertThat(real.getProviderDetails().getJwkSetUri()).isEqualTo(ISSUER + "/jwks");
            return new InMemoryClientRegistrationRepository(
                    ClientRegistration.withClientRegistration(real)
                            .providerConfigurationMetadata(
                                    java.util.Map.of(
                                            "issuer",
                                            ISSUER + "/other",
                                            "id_token_signing_alg_values_supported",
                                            java.util.List.of("RS384")))
                            .userInfoUri(base + "/userinfo")
                            .tokenUri(base + "/token")
                            .jwkSetUri(base + "/jwks")
                            .build());
        }
    }

    @AfterAll
    static void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void pinsUserInfoEndpoint() {
        assertThat(
                        SecurityConfig.registration("client", "secret")
                                .getProviderDetails()
                                .getUserInfoEndpoint()
                                .getUri())
                .isEqualTo(ISSUER + "/oauth2/userinfo");
    }

    @ParameterizedTest
    @ValueSource(strings = {DEV, "https://springboot-java-production-f5e9.up.railway.app"})
    void redirectsToRegisteredWebCallback(String origin) throws Exception {
        var redirect =
                mvc.perform(get(origin + ":443/oauth2/authorization/sidequest"))
                        .andReturn()
                        .getResponse()
                        .getRedirectedUrl();
        var callback =
                UriComponentsBuilder.fromUriString(redirect)
                        .build()
                        .getQueryParams()
                        .getFirst("redirect_uri");
        assertThat(callback).isEqualTo(origin + CALLBACK);
        var uri = java.net.URI.create(callback);
        assertThat(uri.getScheme()).isEqualTo("https");
        assertThat(uri.getHost())
                .doesNotEndWith(".localhost")
                .isNotIn("localhost", "127.0.0.1", "[::1]");
    }

    @Test
    void protectsSessionCookieWithoutForwardedHeaders(@LocalServerPort int port) throws Exception {
        var request =
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:"
                                                + port
                                                + "/oauth2/authorization/sidequest"))
                        .build();
        try (var client =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()) {
            var reply = client.send(request, HttpResponse.BodyHandlers.discarding());
            assertThat(reply.statusCode()).isEqualTo(302);
            assertThat(reply.headers().allValues("Set-Cookie"))
                    .anySatisfy(cookie -> {
                        assertThat(cookie).startsWith("JSESSIONID=");
                        assertThat(cookie.split("; *"))
                                .contains("Secure", "HttpOnly", "SameSite=Lax");
                    });
        }
    }

    @Test
    void requiresOwners() {
        assertThatThrownBy(() -> SecurityConfig.owners(" , "))
                .hasMessageContaining("TODO_OWNER_SUBS");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "valid",
                "issuer",
                "uppercaseScheme",
                "defaultPort",
                "trailingSlash",
                "aud",
                "expired",
                "missingExp",
                "nonce",
                "missingNonce",
                "signature",
                "RS384",
                "missingToken",
                "mismatch"
            })
    void verifiesCodeFlow(String scenario) throws Exception {
        var loggedInSession = login(scenario, "openid profile email");
        if (scenario.equals("valid")) {
            var context =
                    (SecurityContext)
                            loggedInSession.getAttribute(
                                    HttpSessionSecurityContextRepository
                                            .SPRING_SECURITY_CONTEXT_KEY);
            assertThat(context).isNotNull();
            var principal = (OidcUser) context.getAuthentication().getPrincipal();
            assertThat(principal.getIdToken().getClaims()).doesNotContainKeys("email", "name");
            assertThat(principal.getEmail()).isEqualTo("owner@example.test");
            assertThat(principal.getFullName()).isEqualTo("Test Owner");
        }
        mvc.perform(get("/todos").session(loggedInSession))
                .andExpect(
                        scenario.equals("valid") ? status().isOk() : status().is3xxRedirection());
    }

    @Test
    void signInFindsTodosStoredForTheSameSubject() throws Exception {
        var existing = todos.save(new Todo("Saved before the sign-in host moved", "owner-sub"));
        try {
            var session = login("valid", "openid profile email");
            mvc.perform(get("/todos/" + existing.getId()).session(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content").value(existing.getContent()));
        } finally {
            todos.delete(existing);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"profile email", "openid email", "openid profile"})
    void rejectsIncompleteGrantBeforeUserInfo(String granted) throws Exception {
        int before = userInfoCalls.get();
        var session = login("valid", granted);
        assertThat(userInfoCalls.get()).isEqualTo(before);
        mvc.perform(get("/todos").session(session)).andExpect(status().is3xxRedirection());
    }

    @Test
    void onlyMatchedUserInfoSuppliesProfileClaims() throws Exception {
        var session = login("conflict", "openid profile email");
        mvc.perform(get("/todos").session(session)).andExpect(status().isOk());
        var context =
                (SecurityContext)
                        session.getAttribute(
                                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        var user = (OidcUser) context.getAuthentication().getPrincipal();
        assertThat(user.getIdToken().getEmail()).isEqualTo("id-token@example.test");
        assertThat(user.getIdToken().getSubject()).isEqualTo("owner-sub");
        assertThat(user.getEmail()).isEqualTo("owner@example.test");
        assertThat(user.getFullName()).isEqualTo("Test Owner");
        assertThat(user.getEmailVerified()).isTrue();
        assertThat(user.getPicture()).isNull();
        assertThat(user.getAttributes()).doesNotContainKey("picture");
    }

    private MockHttpSession login(String scenario, String granted) throws Exception {
        var session = new MockHttpSession();
        var start =
                mvc.perform(get(DEV + ":443/oauth2/authorization/sidequest").session(session))
                        .andReturn()
                        .getResponse()
                        .getRedirectedUrl();
        assertThat(start).startsWith(ISSUER + "/oauth2/authorize?");
        var params = UriComponentsBuilder.fromUriString(start).build().getQueryParams();
        assertThat(params.getFirst("code_challenge")).isNotBlank();
        assertThat(params.getFirst("code_challenge_method")).isEqualTo("S256");
        assertThat(params.getFirst("redirect_uri")).isEqualTo(DEV + CALLBACK);
        var now = Instant.now();
        var claims =
                new JWTClaimsSet.Builder()
                        .issuer(
                                switch (scenario) {
                                    case "issuer" -> ISSUER + "/other";
                                    case "uppercaseScheme" ->
                                            "HTTPS://auth.lucasarango.space/api/auth";
                                    case "defaultPort" ->
                                            "https://auth.lucasarango.space:443/api/auth";
                                    case "trailingSlash" -> ISSUER + "/";
                                    default -> ISSUER;
                                })
                        .subject("owner-sub")
                        .audience(scenario.equals("aud") ? "other" : "client")
                        .issueTime(Date.from(now.minusSeconds(120)))
                        .expirationTime(
                                scenario.equals("missingExp")
                                        ? null
                                        : Date.from(
                                                now.plusSeconds(
                                                        scenario.equals("expired") ? -1 : 300)))
                        .claim(
                                "nonce",
                                scenario.equals("missingNonce")
                                        ? null
                                        : scenario.equals("nonce")
                                                ? "bad"
                                                : java.net.URLDecoder.decode(
                                                        params.getFirst("nonce"),
                                                        StandardCharsets.UTF_8))
                        .build();
        if (scenario.equals("conflict")) {
            claims =
                    new JWTClaimsSet.Builder(claims)
                            .claim("email", "id-token@example.test")
                            .claim("email_verified", false)
                            .claim("name", "Token Name")
                            .claim("picture", "https://example.test/token.png")
                            .build();
        }
        var jwt =
                new SignedJWT(
                        new JWSHeader.Builder(
                                        scenario.equals("RS384")
                                                ? JWSAlgorithm.RS384
                                                : JWSAlgorithm.RS256)
                                .keyID("test")
                                .build(),
                        claims);
        jwt.sign(
                new RSASSASigner(
                        scenario.equals("signature") ? new RSAKeyGenerator(2048).generate() : key));
        userInfoSub = scenario.equals("mismatch") ? "other-sub" : "owner-sub";
        response =
                "{\"access_token\":\"opaque\",\"token_type\":\"Bearer\""
                        + ",\"scope\":\""
                        + granted
                        + "\""
                        + (scenario.equals("missingToken")
                                ? ""
                                : ",\"id_token\":\"" + jwt.serialize() + "\"")
                        + "}";
        var callback =
                mvc.perform(
                                get(DEV + ":443" + CALLBACK)
                                        .session(session)
                                        .param("code", "test")
                                        .param(
                                                "state",
                                                java.net.URLDecoder.decode(
                                                        params.getFirst("state"),
                                                        StandardCharsets.UTF_8)))
                        .andReturn();
        return (MockHttpSession) callback.getRequest().getSession();
    }
}
