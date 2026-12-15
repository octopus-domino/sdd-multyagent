package org.sdd.orchestrator;

import java.time.Instant;
import java.util.*;

public final class KeycloakProbe {
    public static void main(String[] args) {
        var profiles = Set.of("operator","qa");
        var ids = KeycloakPolicy.bindings("u-1=operator,u-2=qa",profiles);
        var now = Instant.ofEpochSecond(12345);
        var valid = Map.<String,Object>of("azp","sdd-workspace","typ","Bearer","sub","u-1",
            "aud",List.of("sdd-api"),"iat",now,"exp",now.plusSeconds(60),
            "resource_access",Map.of("sdd-api",Map.of("roles",List.of("operator"))));
        if (!"operator".equals(KeycloakPolicy.resolve(ids,valid,now))) throw new AssertionError();
        for (String field : valid.keySet()) {
            var broken = new HashMap<>(valid);
            broken.remove(field);
            if (KeycloakPolicy.resolve(ids,broken,now)!=null) throw new AssertionError(field);
        }
        var invalid = Map.<String,Object>of("sub","u-2","typ","ID","azp","other",
            "aud",List.of("account"),"exp",now,"iat",now.plusSeconds(300),
            "resource_access",Map.of("sdd-api",Map.of("roles",List.of("qa"))));
        invalid.forEach((field,value)->{
            var broken = new HashMap<>(valid);
            broken.put(field,value);
            if(KeycloakPolicy.resolve(ids,broken,now)!=null)throw new AssertionError(field);
        });
        for (var text : List.of("","u=x","u=operator,u=qa","u=qa,v=qa")) {
            try {
                KeycloakPolicy.bindings(text,profiles);
                throw new AssertionError(text);
            } catch (IllegalArgumentException expected) { }
        }
        System.out.println("PASS: verified-claim policy and immutable subject bindings");
    }
}
