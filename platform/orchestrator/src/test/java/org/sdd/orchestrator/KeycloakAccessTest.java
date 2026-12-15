package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;

class KeycloakAccessTest {
    private static final String ISSUER = "http://127.0.0.1:5190/realms/sdd";
    private static final String OLD = "a".repeat(48);
    private static final Access.Settings SETTINGS = new Access.Settings(List.of(
        new Access.Client("operator", OLD, "demo", Set.of("read"))));

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String token(KeyPair pair, String issuer, String role) throws Exception {
        var mapper = new ObjectMapper();
        var now = Instant.now().getEpochSecond();
        String unsigned = encode(mapper.writeValueAsBytes(Map.of("alg","RS256","typ","JWT"))) + "." +
            encode(mapper.writeValueAsBytes(Map.of("sub","user1","iss",issuer,"aud",List.of("sdd-api"),
                "azp","sdd-workspace","typ","Bearer","iat",now,"exp",now+120,
                "resource_access", Map.of("sdd-api",Map.of("roles",List.of(role))))));
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(unsigned.getBytes(StandardCharsets.US_ASCII));
        return unsigned + "." + encode(signer.sign());
    }

    private static Access.Identity authenticate(Access access, String token) {
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization","Bearer " + token);
        return access.authenticate(request);
    }

    @Test void onlyPinnedKeyAndBoundRoleCanUseLocalSso() throws Exception {
        var rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        var pair = rsa.generateKeyPair();
        var key = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        var access = new KeycloakAccess(ISSUER,"user1=operator",true,key).create(SETTINGS);
        assertEquals("operator", authenticate(access,token(pair,ISSUER,"operator")).id());
        for (String invalid : List.of(OLD, token(pair,ISSUER,"other"), token(pair,ISSUER + "2","operator"),
                token(rsa.generateKeyPair(),ISSUER,"operator"))) {
            assertThrows(ApiError.class, () -> authenticate(access,invalid));
        }
    }

    @Test void loopbackRequiresExplicitOptInAndKey() {
        assertThrows(IllegalArgumentException.class,
            () -> new KeycloakAccess(ISSUER,"user1=operator",false,"").create(SETTINGS));
        assertThrows(IllegalArgumentException.class,
            () -> new KeycloakAccess(ISSUER,"user1=operator",true,""));
        assertThrows(IllegalArgumentException.class,
            () -> new KeycloakAccess("http://example.org/realms/sdd","user1=operator",true,"key"));
        assertEquals("operator",authenticate(new KeycloakAccess("","",false,"").create(SETTINGS),OLD).id());
    }
}
