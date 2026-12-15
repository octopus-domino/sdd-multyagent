package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.OrchestratorSettings;
import org.sdd.orchestrator.bpmn.BpmnAgentExecutor.Context;

/** Pins the approved context and checks returned references. */
record AgentKnowledge(OrchestratorSettings settings, LocalJsonClient client, ObjectMapper mapper) {
    public Context pin(String storyId,String service,String query,UUID operation){
        Input.identifier(storyId);Input.identifier(service);
        ObjectNode body=mapper.createObjectNode().put("storyId",storyId).put("service",service).put("query",query)
            .put("mode",settings.searchMode()).put("limit",8).put("maxChars",6000);
        return context(client.pinContext(settings.knowledgeEndpoint(),body,settings.knowledgeToken(),settings.timeoutSeconds(),operation),storyId,null);
    }
    Context read(UUID id,String storyId){
        try{return context(client.getContextPackage(settings.knowledgeEndpoint(),id,settings.knowledgeToken(),settings.timeoutSeconds()).body(),storyId,id);}
        catch(ApiError error){throw new ApiError(error.status(),"agent-context-"+error.code());}
    }
    private Context context(JsonNode row,String story,UUID expected){
        UUID id;
        try{id=UUID.fromString(row.path("id").asText());}catch(RuntimeException invalid){throw ApiError.unavailable("invalid-context-package");}
        JsonNode items=row.path("items");
        if(expected!=null&&!expected.equals(id)||!story.equals(row.path("storyId").asText())||!items.isArray()||items.isEmpty()||items.size()>8)
            throw ApiError.unavailable("context-missing-or-invalid");
        for(JsonNode item:items){
            if(!item.path("content").isTextual()||!item.path("documentId").isTextual()||!item.path("revision").isTextual()
                ||!item.path("approvalRef").isTextual()||!item.path("sha256").asText().matches("[a-f0-9]{64}"))throw ApiError.unavailable("invalid-context-item");
            Input.rejectKeyMaterial(item.path("content").asText());
        }
        return new Context(id,story,items);
    }

    @Override public String toString(){return "AgentKnowledge";}
}
