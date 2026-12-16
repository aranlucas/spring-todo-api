package com.aranlucas.todo.security;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoginTests {
    static final String ISSUER = "https://auth.aranlucas.workers.dev/api/auth";
    static HttpServer server;
    static RSAKey key;
    static volatile String response;
    @Autowired MockMvc mvc;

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
                        byte[] json =
                                (exchange.getRequestURI().getPath().equals("/jwks")
                                                ? new JWKSet(key.toPublicJWK()).toString()
                                                : response)
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, json.length);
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
    void requiresOwners() {
        assertThatThrownBy(() -> SecurityConfig.owners(" , "))
                .hasMessageContaining("TODO_OWNER_SUBS");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "valid",
                "issuer",
                "aud",
                "expired",
                "missingExp",
                "nonce",
                "missingNonce",
                "signature",
                "RS384",
                "missingToken"
            })
    void verifiesCodeFlow(String scenario) throws Exception {
        var session = new MockHttpSession();
        var start =
                mvc.perform(get("/oauth2/authorization/sidequest").session(session))
                        .andReturn()
                        .getResponse()
                        .getRedirectedUrl();
        assertThat(start).startsWith(ISSUER + "/oauth2/authorize?");
        var params = UriComponentsBuilder.fromUriString(start).build().getQueryParams();
        assertThat(params.getFirst("code_challenge")).isNotBlank();
        assertThat(params.getFirst("code_challenge_method")).isEqualTo("S256");
        assertThat(params.getFirst("redirect_uri"))
                .isEqualTo("http://localhost/login/oauth2/code/sidequest");
        var now = Instant.now();
        var claims =
                new JWTClaimsSet.Builder()
                        .issuer(scenario.equals("issuer") ? ISSUER + "/other" : ISSUER)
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
                                                        java.nio.charset.StandardCharsets.UTF_8))
                        .build();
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
        response =
                "{\"access_token\":\"opaque\",\"token_type\":\"Bearer\""
                        + (scenario.equals("missingToken")
                                ? ""
                                : ",\"id_token\":\"" + jwt.serialize() + "\"")
                        + "}";
        var callback =
                mvc.perform(
                                get("/login/oauth2/code/sidequest")
                                        .session(session)
                                        .param("code", "test")
                                        .param(
                                                "state",
                                                java.net.URLDecoder.decode(
                                                        params.getFirst("state"),
                                                        java.nio.charset.StandardCharsets.UTF_8)))
                        .andReturn();
        mvc.perform(get("/todos").session((MockHttpSession) callback.getRequest().getSession()))
                .andExpect(
                        scenario.equals("valid") ? status().isOk() : status().is3xxRedirection());
    }
}
