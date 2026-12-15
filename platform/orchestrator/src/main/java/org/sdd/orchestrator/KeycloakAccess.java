package org.sdd.orchestrator;

import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.sdd.common.Access;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** One realm per deployment. No client secret, username lookup or token fallback. */
@RestController
public final class KeycloakAccess {
    private final String issuer;
    private final String bindings;

    public KeycloakAccess(@Value("${SDD_KEYCLOAK_ISSUER:}") String issuer,
                          @Value("${SDD_KEYCLOAK_BINDINGS:}") String bindings) {
        this.issuer = issuer;
        this.bindings = bindings;
    }

    @GetMapping("/v1/auth/config")
    public Map<String,String> config() {
        return issuer.isEmpty() ? Map.of("mode","pilot")
            : Map.of("mode","keycloak","issuer",issuer,"clientId","sdd-workspace");
    }

    public Access create(Access.Settings settings) {
        if (issuer.isEmpty() && bindings.isEmpty()) return new Access(settings);
        URI url = URI.create(issuer);
        if (!"https".equals(url.getScheme()) || url.getHost() == null || url.getUserInfo() != null
                || url.getQuery() != null || url.getFragment() != null
                || !url.getRawPath().matches("/realms/[a-zA-Z0-9._-]+") || url.normalize().compareTo(url)!=0) {
            throw new IllegalArgumentException("Expected HTTPS Keycloak realm issuer");
        }
        var profiles = settings.clients().stream().collect(Collectors.toUnmodifiableMap(
            Access.Client::id, c -> new Access.Identity(c.id(), c.scope(), Set.copyOf(c.permissions()))));
        var subjects = KeycloakPolicy.bindings(bindings, profiles.keySet());
        var decoder = NimbusJwtDecoder.withJwkSetUri(issuer+"/protocol/openid-connect/certs")
            .jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        return new Access(settings, token -> {
            try {
                var jwt = decoder.decode(token);
                var id = KeycloakPolicy.resolve(subjects, jwt.getClaims(), Instant.now());
                return id == null ? null : profiles.get(id);
            } catch (JwtException | IllegalArgumentException | ClassCastException denied) {
                return null;
            }
        });
    }
}
