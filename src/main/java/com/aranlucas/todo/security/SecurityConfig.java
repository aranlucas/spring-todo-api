package com.aranlucas.todo.security;

import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.client.oidc.authentication.*;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.core.converter.ClaimTypeConverter;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.Assert;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class SecurityConfig {

    private static final String ISSUER = "https://auth.aranlucas.workers.dev/api/auth";

    @Bean
    ClientRegistrationRepository clients(
            @Value("${SIDEQUEST_CLIENT_ID}") String id,
            @Value("${SIDEQUEST_CLIENT_SECRET}") String secret) {
        return new InMemoryClientRegistrationRepository(registration(id, secret));
    }

    static ClientRegistration registration(String id, String secret) {
        Assert.hasText(id, "SIDEQUEST_CLIENT_ID is required");
        Assert.hasText(secret, "SIDEQUEST_CLIENT_SECRET is required");
        // Fixed metadata prevents discovery from changing the issuer or trusted endpoints.
        return ClientRegistration.withRegistrationId("sidequest")
                .clientId(id)
                .clientSecret(secret)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientSettings(
                        ClientRegistration.ClientSettings.builder().requireProofKey(true).build())
                .scope("openid", "profile", "email")
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .issuerUri(ISSUER)
                .authorizationUri(ISSUER + "/oauth2/authorize")
                .tokenUri(ISSUER + "/oauth2/token")
                .userInfoUri(ISSUER + "/oauth2/userinfo")
                .userNameAttributeName("sub")
                .jwkSetUri(ISSUER + "/jwks")
                .build();
    }

    @Bean
    JwtDecoderFactory<ClientRegistration> idTokens() {
        var factory = new OidcIdTokenDecoderFactory();
        factory.setJwsAlgorithmResolver(client -> SignatureAlgorithm.RS256);
        // Spring's default URL conversion normalizes the scheme before validators see it.
        factory.setClaimTypeConverterFactory(client -> {
            var converters =
                    new HashMap<>(OidcIdTokenDecoderFactory.createDefaultClaimTypeConverters());
            converters.remove(JwtClaimNames.ISS);
            return new ClaimTypeConverter(converters);
        });
        factory.setJwtValidatorFactory(client -> {
            var validator = new OidcIdTokenValidator(client);
            validator.setClockSkew(Duration.ZERO);
            return new DelegatingOAuth2TokenValidator<>(
                    new JwtClaimValidator<>(JwtClaimNames.ISS, ISSUER::equals), validator);
        });
        return factory;
    }

    private static OAuth2UserService<OidcUserRequest, OidcUser> sidequestUsers() {
        var delegate = new OidcUserService();
        return request -> {
            if (!request.getAccessToken()
                    .getScopes()
                    .containsAll(request.getClientRegistration().getScopes())) {
                throw new OAuth2AuthenticationException(
                        new OAuth2Error(OAuth2ErrorCodes.INVALID_SCOPE));
            }
            var verified = delegate.loadUser(request);
            if (verified.getUserInfo() == null) {
                throw new OAuth2AuthenticationException(new OAuth2Error("missing_user_info"));
            }
            return new SidequestUser(verified);
        };
    }

    static Set<String> owners(String configured) {
        Set<String> result = new HashSet<>();
        for (String sub : configured.split(",")) {
            if (!sub.isBlank()) result.add(sub.strip());
        }
        Assert.isTrue(
                !result.isEmpty() && result.stream().allMatch(sub -> sub.length() <= 255),
                "TODO_OWNER_SUBS requires valid shared subjects");
        return result;
    }

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http, @Value("${TODO_OWNER_SUBS:}") String configured) throws Exception {
        var allowed = owners(configured);
        http.authorizeHttpRequests(authorize ->
                        authorize
                                .requestMatchers(
                                        "/actuator/health",
                                        "/actuator/health/**",
                                        "/swagger-ui.html",
                                        "/swagger-ui/**",
                                        "/v3/api-docs/**",
                                        "/oauth2/**",
                                        "/login/**",
                                        "/error")
                                .permitAll()
                                .anyRequest()
                                .access((authentication, request) ->
                                        new AuthorizationDecision(
                                                authentication.get().getPrincipal()
                                                                instanceof OidcUser user
                                                        && allowed.contains(
                                                                user.getIdToken().getSubject()))))
                .oauth2Login(login ->
                        login.userInfoEndpoint(info -> info.oidcUserService(sidequestUsers())))
                .logout(Customizer.withDefaults());
        return http.build();
    }
}
