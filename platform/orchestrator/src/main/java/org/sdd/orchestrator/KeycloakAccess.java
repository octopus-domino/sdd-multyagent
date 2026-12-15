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
    static final String LOCAL_ISSUER = "http://127.0.0.1:5190/realms/sdd";
    private final boolean local;
    private final String localKey;
    private final String issuer;
    private final String bindings;

    public KeycloakAccess(@Value("${SDD_KEYCLOAK_ISSUER:}") String issuer,
                          @Value("${SDD_KEYCLOAK_BINDINGS:}") String bindings,
                          @Value("${SDD_KEYCLOAK_LOCAL:false}") boolean local,
                          @Value("${SDD_KEYCLOAK_LOCAL_KEY:}") String localKey) {
        this.localKey = localKey;
        if (local == localKey.isBlank()) throw new IllegalArgumentException("Invalid local signing key configuration");
        this.local = local;
        if (local && !LOCAL_ISSUER.equals(issuer)) throw new IllegalArgumentException("Invalid local issuer");
        this.issuer = issuer;
        this.bindings = bindings;
    }

    @GetMapping("/v1/auth/config")
    public Map<String,String> config() {
        return issuer.isEmpty() ? Map.of("mode","pilot")
            : Map.of("mode","keycloak","issuer",issuer,"clientId","sdd-workspace");
    }

    private NimbusJwtDecoder decoder() {
        if (!local) return NimbusJwtDecoder.withJwkSetUri(issuer+"/protocol/openid-connect/certs")
            .jwsAlgorithm(SignatureAlgorithm.RS256).build();
        try {
            var bytes = java.util.Base64.getDecoder().decode(localKey);
            var key = java.security.KeyFactory.getInstance("RSA").generatePublic(
                new java.security.spec.X509EncodedKeySpec(bytes));
            return NimbusJwtDecoder.withPublicKey((java.security.interfaces.RSAPublicKey) key)
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        } catch (java.security.GeneralSecurityException invalid) {
            throw new IllegalArgumentException("Invalid local Keycloak public key", invalid);
        }
    }

    public Access create(Access.Settings settings) {
        if (issuer.isEmpty() && bindings.isEmpty()) return new Access(settings);
        URI url = URI.create(issuer);
        if ((!local && !"https".equals(url.getScheme())) || url.getHost() == null || url.getUserInfo() != null
                || url.getQuery() != null || url.getFragment() != null
                || !url.getRawPath().matches("/realms/[a-zA-Z0-9._-]+") || url.normalize().compareTo(url)!=0) {
            throw new IllegalArgumentException("Expected HTTPS Keycloak realm issuer");
        }
        var profiles = settings.clients().stream().collect(Collectors.toUnmodifiableMap(
            Access.Client::id, c -> new Access.Identity(c.id(), c.scope(), Set.copyOf(c.permissions()))));
        var subjects = KeycloakPolicy.bindings(bindings, profiles.keySet());
        var decoder = decoder();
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
