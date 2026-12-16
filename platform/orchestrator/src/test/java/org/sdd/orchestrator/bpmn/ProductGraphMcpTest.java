package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.Map;
import com.fasterxml.jackson.databind.JsonNode;
import static org.junit.jupiter.api.Assertions.*;

class ProductGraphMcpTest {
    private final ObjectMapper json=new ObjectMapper();
    private final HttpClient client=HttpClient.newHttpClient();
    private URI uri;
    private String secret;
    private HttpResponse<String> send(String bearer,String method,Object params)throws Exception{
        var payload=json.writeValueAsString(Map.of("jsonrpc","2.0","id",1,"method",method,"params",params));
        var request=HttpRequest.newBuilder(uri).header("Authorization","Bearer "+bearer)
            .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        return client.send(request,HttpResponse.BodyHandlers.ofString());
    }
    private JsonNode call(String name,String id)throws Exception{
        return json.readTree(send(secret,"tools/call",Map.of("name",name,"arguments",Map.of("id",id))).body()).path("result");
    }
    @Test void linkedAndPrivateReferencesAreSeparated()throws Exception{
        var g=new ProductGraph();
        g.external(json.readTree("""
            {"notes":[{"id":"D","title":"Decision","body":"text","links":[{"type":"uses","target":"note:F"},
            {"type":"documents","target":"note:P"}],"share":true},
            {"id":"P","title":"local","body":"private","links":[],"share":false},
            {"id":"F","title":"File","body":"file","links":[],"share":true}],"paths":[],"ref":"workspace"}
            """));
        var rows=ProductGraphStore.shared(g);
        assertEquals(2,rows.size());
        assertEquals("product",rows.getFirst().stage());
        assertEquals(java.util.List.of("note:F"),rows.getFirst().links());
        assertFalse(rows.toString().contains("private"));
        try(var session=new MemoryMcp(json,rows,4)){
            var wire=json.createObjectNode();
            wire.putArray("messages").addObject().put("content","prompt");
            session.attach(wire);
            var file=Path.of(System.getProperty("user.home"),".sdd-memory-"+wire.at("/messages/0/content").asText().split(" ")[1].lines().findFirst().orElseThrow());
            String[] parts=Files.readString(file).split(" ");
            uri=URI.create("http://127.0.0.1:"+parts[0]+"/mcp");secret=parts[1];
            assertFalse(wire.toString().contains("Decision"));
            String list=send(secret,"tools/call",Map.of("name","find_objects","arguments",Map.of("stage","product","query","Decision"))).body();
            assertTrue(list.contains("note:D"));
            assertFalse(list.contains("note:P"));
            assertTrue(call("related_objects","note:D").toString().contains("note:F"));
            assertTrue(call("read_object","note:D").toString().contains("Decision"));
            assertTrue(call("read_object","note:P").path("isError").asBoolean());
        }
        assertThrows(org.sdd.common.ApiError.class,()->g.external(json.readTree("""
            {"ref":"markdown","paths":[],"notes":[{"id":"Z","title":"Z","share":true,"body":"x","links":[],"status":"APPROVED"}]}
            """)));
    }
}
