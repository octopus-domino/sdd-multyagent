package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Single request boundary shared by repository reads, commits and pull requests. */
@FunctionalInterface
interface GitHubRequests {
    JsonNode request(String method,String path,JsonNode body,boolean optional404);
    default JsonNode get(String path){return request("GET",path,null,false);}
    default JsonNode post(String path,JsonNode data){return request("POST",path,data,false);}
}
