package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MemoryMcpTest {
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
    @Test void scopedToolsAndBudget()throws Exception{
        var rows=List.of(new ObjectLedger.Entry("requirements",3,"REQ_A","REQUIREMENT","private requirement","",List.of()),
            new ObjectLedger.Entry("architecture",1,"ADR_A","ADR","protected text","",List.of("REQ_A")));
        Path file;
        try(var session=new MemoryMcp(json,rows,4)){
            var wire=json.createObjectNode();
            wire.putArray("messages").addObject().put("content","prompt");
            session.attach(wire);
            file=Path.of(System.getProperty("user.home"),".sdd-memory-"+wire.at("/messages/0/content").asText().split("[ \\n]")[1]);
            String[] parts=Files.readString(file).split(" ");
            uri=URI.create("http://127.0.0.1:"+parts[0]+"/mcp");secret=parts[1];
            assertFalse(wire.toString().contains(secret));
            assertEquals(403,send("wrong","tools/list",Map.of()).statusCode());
            assertEquals(3,json.readTree(send(secret,"tools/list",Map.of()).body()).at("/result/tools").size());
            assertTrue(call("read_object","REQ_A").toString().contains("private requirement"));
            var links=call("related_objects","REQ_A").toString();
            assertTrue(links.contains("ADR_A"));assertFalse(links.contains("protected text"));
            assertTrue(call("read_object","OTHER_RUN").path("isError").asBoolean());
            assertTrue(call("write","REQ_A").path("isError").asBoolean());
            assertTrue(call("read_object","REQ_A").toString().contains("exhausted"));
            var metrics=new HashMap<String,Object>();session.record(metrics);
            assertEquals(4,metrics.get("mcpCalls"));
        }
        assertFalse(Files.exists(file));
    }
}
