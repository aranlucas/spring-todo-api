package com.aranlucas.todo.security;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;

/** Keep the verified token intact while sourcing profile attributes only from matched UserInfo. */
final class SidequestUser extends DefaultOAuth2User implements OidcUser {
    private final OidcIdToken idToken;
    private final OidcUserInfo userInfo;

    SidequestUser(OidcUser verified) {
        super(verified.getAuthorities(), attributes(verified), "sub");
        idToken = verified.getIdToken();
        userInfo = verified.getUserInfo();
    }

    private static Map<String, Object> attributes(OidcUser verified) {
        var claims = new HashMap<>(verified.getUserInfo().getClaims());
        var token = verified.getIdToken().getClaims();
        for (String key :
                List.of(
                        "iss",
                        "sub",
                        "aud",
                        "exp",
                        "iat",
                        "auth_time",
                        "nonce",
                        "acr",
                        "amr",
                        "azp",
                        "at_hash",
                        "c_hash",
                        "sid")) {
            if (token.containsKey(key)) claims.put(key, token.get(key));
            else claims.remove(key);
        }
        return claims;
    }

    @Override
    public Map<String, Object> getClaims() {
        return getAttributes();
    }

    @Override
    public OidcIdToken getIdToken() {
        return idToken;
    }

    @Override
    public OidcUserInfo getUserInfo() {
        return userInfo;
    }
}
