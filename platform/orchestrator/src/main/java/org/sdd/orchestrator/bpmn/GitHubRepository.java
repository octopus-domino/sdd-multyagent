package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.bpmn.BpmnGitHubExecutor.Config;

/** Repository identity, allowed branches and commit references. */
record GitHubRepository(BpmnGitHubExecutor.Config config, GitHubRequests transport) {
    static boolean sha(String value){return value!=null&&value.matches("[a-f0-9]{40}");}
    static String hash(JsonNode row){String s=row.path("sha").asText();if(!sha(s))throw ApiError.unavailable("bpmn-git-sha");return s;}
    String enc(String value){return URLEncoder.encode(value,StandardCharsets.UTF_8);}
    /** Fail closed on unknown visibility, changed repository identity or archived state. */
    static boolean repositoryAdmitted(Config config,JsonNode repo){
        return repo.path("id").asLong(-1)==config.repositoryId()&&config.repository().equalsIgnoreCase(repo.path("full_name").asText())
            &&repo.path("private").isBoolean()&&repo.path("archived").isBoolean()&&!repo.path("archived").asBoolean()
            &&(repo.path("private").asBoolean()||config.allowPublicSynthetic());
    }
    /** Resolve immutable Git coordinates on the server. No user-supplied URL or Git credentials. */
    Config resolveBase(){
        JsonNode repo=transport.get("");
        var resolved=new Config(config.repository(),repo.path("id").asLong(-1),config.baseBranch(),
            ref(config.baseBranch(),false),config.reviewers(),config.acceptance(),false);
        if(!repositoryAdmitted(resolved,repo))throw ApiError.invalid("bpmn-git-repository-not-admitted");
        return resolved;
    }
    public void verifyRepository(){
        if(!repositoryAdmitted(config,transport.get("")))throw ApiError.invalid("bpmn-git-repository-not-admitted");
    }
    String branch(UUID run){return "sdd/"+run.toString();}
    String ref(String branch,boolean optional){
        var value=transport.request("GET","/git/ref/heads/"+branch,null,optional);
        if(value==null)return null;
        if(!("refs/heads/"+branch).equals(value.path("ref").asText()))throw ApiError.unavailable("bpmn-git-ref");
        return hash(value.path("object"));
    }

    @Override public String toString(){return "GitHubRepository";}
}
