package org.sdd.orchestrator;

import java.time.Instant;
import java.util.*;

/** Applies only to cryptographically verified access tokens. */
final class KeycloakPolicy {
    private KeycloakPolicy() {}

    static Map<String,String> bindings(String config, Set<String> profiles) {
        var result = new HashMap<String,String>();
        for (String pair : config.split(",", -1)) {
            String[] parts = pair.strip().split("=", -1);
            if (parts.length != 2 || !parts[0].matches("[a-zA-Z0-9_.:-]{1,255}")
                    || !profiles.contains(parts[1]) || result.containsValue(parts[1])
                    || result.putIfAbsent(parts[0],parts[1]) != null) {
                throw new IllegalArgumentException("Invalid SDD_KEYCLOAK_BINDINGS");
            }
        }
        return Map.copyOf(result);
    }

    static String resolve(Map<String,String> subjects, Map<String,Object> claims, Instant now) {
        if (!"sdd-workspace".equals(claims.get("azp")) || !"Bearer".equals(claims.get("typ"))
            || !(claims.get("sub") instanceof String sub)
            || !(claims.get("exp") instanceof Instant expiration) || !now.isBefore(expiration)
            || !(claims.get("iat") instanceof Instant issued) || issued.isAfter(now.plusSeconds(30))
            || !(claims.get("aud") instanceof Collection<?> aud) || !aud.contains("sdd-api")
            || !(claims.get("resource_access") instanceof Map<?,?> resources)
            || !(resources.get("sdd-api") instanceof Map<?,?> client)
            || !(client.get("roles") instanceof Collection<?> roles)) return null;
        String id = subjects.get(sub);
        return id != null && roles.contains(id) ? id : null;
    }
}
