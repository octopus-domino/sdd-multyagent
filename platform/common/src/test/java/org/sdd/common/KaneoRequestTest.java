package org.sdd.common;

import java.net.URI;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class KaneoRequestTest {
    @Test void usesExplicitHttp11AndJsonNegotiation(){
        var request=LocalJsonClient.kaneoRequest("/api/workspace",15).GET().build();
        assertEquals(URI.create("http://127.0.0.1:8095/api/workspace"),request.uri());
        assertEquals(HttpClient.Version.HTTP_1_1,request.version().orElseThrow());
        assertEquals("application/json",request.headers().firstValue("Accept").orElseThrow());
        assertTrue(request.headers().firstValue("Authorization").isEmpty());
        assertEquals(15,request.timeout().orElseThrow().toSeconds());
        assertThrows(IllegalArgumentException.class,()->LocalJsonClient.kaneoRequest("//external",15));
    }
    @Test void transportDiagnosticsDoNotExposeMessages(){
        assertEquals("kaneo-connect-failed",LocalJsonClient.kaneoFailureCode(new ExecutionException(new ConnectException("private details"))));
        assertEquals("kaneo-transport-timeout",LocalJsonClient.kaneoFailureCode(new ExecutionException(new HttpTimeoutException("private details"))));
        assertEquals("kaneo-client-failed",LocalJsonClient.kaneoFailureCode(new IllegalStateException("private details")));
    }
}
