package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.sdd.common.ApiError;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RequirementsEditorTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private ObjectNode original() throws Exception {
        return (ObjectNode)mapper.readTree("""
            {"schemaVersion":"1.0","stepId":"requirements","title":"ТЗ","summary":"План",
            "nodes":[{"id":"REQ_001","kind":"REQUIREMENT","title":"Сложение","statement":"Сложить числа","links":[]},
            {"id":"AC_001","kind":"CRITERION","title":"Проверка","statement":"1+1=2","links":["REQ_001"]}],
            "files":{},"apiChange":"NONE"}
            """);
    }
    private ObjectNode request(ObjectNode old) {
        var request=mapper.createObjectNode().put("title","ТЗ").put("summary","План");
        request.set("nodes",old.path("nodes").deepCopy());return request;
    }
    @Test void editExistingAndAddRequirementWithCriterion() throws Exception {
        var old=original();var request=request(old);
        var nodes=(com.fasterxml.jackson.databind.node.ArrayNode)request.path("nodes");
        ((ObjectNode)nodes.get(0)).put("statement","Сложить два десятичных числа");
        nodes.addObject().put("id","REQ_002").put("kind","REQUIREMENT").put("title","Деление").put("statement","Делить числа").putArray("links");
        nodes.addObject().put("id","AC_002").put("kind","CRITERION").put("title","Проверка").put("statement","4/2=2").putArray("links").add("REQ_002");
        var revised=RequirementsEditor.candidate(old,request,mapper);
        assertEquals(4,revised.path("nodes").size());
        assertEquals("Сложить два десятичных числа",revised.path("nodes").get(0).path("statement").asText());
        assertEquals("Сложить числа",old.path("nodes").get(0).path("statement").asText());
    }
    @Test void rejectsRemovedRenamedDuplicateAndUnknownLinks() throws Exception {
        var old=original();var removed=request(old);
        ((com.fasterxml.jackson.databind.node.ArrayNode)removed.path("nodes")).remove(0);
        assertThrows(ApiError.class,()->RequirementsEditor.candidate(old,removed,mapper));
        var renamed=request(old);((ObjectNode)renamed.path("nodes").get(0)).put("id","REQ_NEW");
        assertThrows(ApiError.class,()->RequirementsEditor.candidate(old,renamed,mapper));
        var duplicate=request(old);((ObjectNode)duplicate.path("nodes").get(1)).put("id","REQ_001");
        assertThrows(ApiError.class,()->RequirementsEditor.candidate(old,duplicate,mapper));
        var dangling=request(old);((ObjectNode)dangling.path("nodes").get(1)).putArray("links").add("REQ_UNKNOWN");
        assertThrows(ApiError.class,()->RequirementsEditor.candidate(old,dangling,mapper));
    }
}
