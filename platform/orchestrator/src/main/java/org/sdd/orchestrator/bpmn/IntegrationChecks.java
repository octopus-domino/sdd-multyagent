package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.sdd.common.*;
import org.sdd.orchestrator.OrchestratorSettings;
import org.sdd.orchestrator.Workflow;

/** Bound to the one admitted team. No raw HTTP data or credential is returned or persisted. */
final class IntegrationChecks {
    private final OrchestratorSettings settings;
    private final LocalJsonClient client;
    private final ObjectMapper json;
    private final String gitDefault,kaneoDefault;
    private final Map<String,String> overrides=new ConcurrentHashMap<>();
    private static final HttpClient HTTP=HttpClient.newBuilder().proxy(ProxySelector.of(null))
        .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(4)).build();

    IntegrationChecks(OrchestratorSettings settings,LocalJsonClient client,ObjectMapper json,String git,String kaneo){
        this.settings=settings;this.client=client;this.json=json;gitDefault=git;kaneoDefault=kaneo;
    }
    private static String gitKey(String repo){return "github/"+repo.toLowerCase(Locale.ROOT);}
    String github(String repo){return overrides.getOrDefault(gitKey(repo),gitDefault);}
    String kaneo(String project){return overrides.getOrDefault("kaneo/"+project,kaneoDefault);}
    static String fingerprint(String value){return Workflow.hash(value).substring(0,12).toUpperCase(Locale.ROOT);}
    private static void require(boolean valid,String code){if(!valid)throw ApiError.unavailable(code);}
    private static String family(String token){
        return token.startsWith("github_pat_")?"Fine-grained PAT":token.startsWith("ghp_")?"Classic PAT":"GitHub";
    }
    private static void describe(Map<String,Object> out,String token,boolean git,boolean temporary){
        out.put("fingerprint",fingerprint(token));
        out.put("temporary",temporary);
        if(git)out.put("family",family(token));
    }
    Map<String,Object> check(String kind,ProjectRegistry.Settings target,String replacement,String expected){
        var out=new LinkedHashMap<String,Object>();
        boolean git="github".equals(kind),board="kaneo".equals(kind);
        String key=git?gitKey(target.github().repository()):"kaneo/"+target.kaneo().projectId();
        String fallback=git?gitDefault:kaneoDefault;
        String old=overrides.getOrDefault(key,fallback);
        if(git||board)describe(out,old,git,overrides.containsKey(key));
        try{
            if(replacement!=null){
                require((git||board)&&fingerprint(old).equals(expected),"integration-stale");
                require(replacement.matches("[!-~]{20,1024}")&&
                    (git?replacement.matches("(github_pat_|ghp_)[A-Za-z0-9_]+"):!replacement.startsWith("github_pat_")&&!replacement.startsWith("ghp_")),
                    "integration-credential");
            }
            String token=replacement==null?old:replacement;
            var facts=new LinkedHashMap<String,Object>();
            switch(kind){
                case "github" -> githubCheck(target.github(),token,facts);
                case "kaneo" -> new KaneoTaskExecutor(client,json,target.kaneo(),token).verifyBoard(target.kaneo().teamId());
                case "models" -> models(target,facts);
                case "tools" -> receipts();
                case "knowledge" -> {
                    var health=exchange(URI.create("http://127.0.0.1:8187/actuator/health"),null,null,200,null);
                    require("UP".equals(health.path("status").asText()),"knowledge-unavailable");
                }
                default -> throw ApiError.invalid("integration-target");
            }
            if(replacement!=null){
                // Atomic per destination. In-flight executors keep their original immutable credentials.
                overrides.compute(key,(k,current)->{
                    require(old.equals(current==null?fallback:current),"integration-stale");
                    return replacement.equals(fallback)?null:replacement;
                });
                describe(out,replacement,git,!replacement.equals(fallback));
            }
            out.putAll(facts);
            out.put("ok",true);
        }catch(ApiError e){
            out.put("ok",false);out.put("error",e.code());
        }catch(RuntimeException e){
            out.put("ok",false);out.put("error","integration-unavailable");
        }
        out.put("checkedAt",Instant.now().toString());
        return out;
    }
    private void githubCheck(BpmnGitHubExecutor.Config config,String token,Map<String,Object> out){
        var account=exchange(URI.create("https://api.github.com/user"),token,null,200,out);
        String login=account.path("login").asText();
        require(login.matches("[A-Za-z0-9-]{1,39}"),"integration-account");
        if(config.acceptance()==BpmnGitHubExecutor.Acceptance.SINGLE_OPERATOR_PILOT)
            require(config.reviewers().stream().anyMatch(login::equalsIgnoreCase),"integration-owner");
        var git=new BpmnGitHubExecutor(config,token,json,"probe");
        var repo=git.request("GET","",null,false);
        require(BpmnGitHubExecutor.repositoryAdmitted(config,repo),"bpmn-git-repository-not-admitted");
        git.verifyAdmission();
        out.put("login",login);
        if(repo.at("/permissions/push").isBoolean())out.put("accountPush",repo.at("/permissions/push").booleanValue());
    }
    void preflight(ProjectRegistry.Settings target){
        try{models(target,new HashMap<>());}
        catch(ApiError error){throw error;}
        catch(RuntimeException failure){throw ApiError.unavailable("integration-unavailable");}
    }
    private void models(ProjectRegistry.Settings target,Map<String,Object> out){
        require(!target.models().isEmpty(),"project-model-changed");
        var base=LocalEndpoint.validate(settings.gatewayEndpoint());
        var catalog=exchange(base.resolve("/v1/models"),settings.gatewayToken(),null,200,null);
        Set<String> adapters=new TreeSet<>();
        for(var pin:target.models().values()){
            int matches=0;
            for(var item:catalog.path("data")){
                if(!pin.profile().equals(item.path("id").asText()))continue;
                matches++;
                require("CHAT".equals(item.path("capability").asText())&&pin.revision().equals(item.path("revision").asText())
                    &&pin.sha256().equals(item.path("sha256").asText())&&item.path("maxOutputTokens").asInt()>=settings.maxOutputTokens(),
                    "project-model-changed");
            }
            require(matches==1,"project-model-changed");
            if(pin.revision().startsWith("codex-cli-"))adapters.add(pin.profile());
        }
        for(String profile:adapters){
            var status=exchange(base.resolve("/v1/models/status"),settings.gatewayToken(),json.createObjectNode().put("model",profile),200,null);
            String reason=status.path("reason").asText("");
            if(!status.path("available").isBoolean()||!status.path("available").booleanValue()||!"ready".equals(reason))
                throw ApiError.unavailable(Set.of("login","version","timeout","disk","local","quarantined").contains(reason)
                    ?"integration-adapter-"+reason:"integration-adapter");
        }
        out.put("codex",!adapters.isEmpty());
    }
    private void receipts(){
        // Only a lookup of a never-issued receipt. No execution, validation or insertion.
        var body=json.createObjectNode().put("receiptId",UUID.randomUUID().toString())
            .put("runId",UUID.randomUUID().toString()).put("snapshotSha256","a".repeat(64));
        var result=exchange(LocalEndpoint.validate(settings.toolEndpoint()).resolve("/v1/tools/evidence"),
            settings.toolEvidenceToken(),body,404,null);
        require("receipt-not-found".equals(result.path("code").asText()),"integration-receipts");
    }
    private JsonNode exchange(URI uri,String token,JsonNode body,int expected,Map<String,Object> github){
        var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).header("Accept","application/json")
            .header("User-Agent","SDD-local-synthetic");
        if(token!=null)request.header("Authorization","Bearer "+token);
        if(body!=null)request.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        try{
            var response=HTTP.send(request.build(),HttpResponse.BodyHandlers.ofInputStream());
            try(var stream=response.body()){
                int status=response.statusCode();
                require(status==expected,github==null?"integration-http-"+status:"bpmn-git-api-read-"+status);
                if(github!=null)response.headers().firstValue("GitHub-Authentication-Token-Expiration")
                    .filter(v->v.matches("[0-9:T +Z-]{10,40}(UTC)?")).ifPresent(v->github.put("expires",v));
                byte[] bytes=stream.readNBytes(524289);
                require(bytes.length<=524288,"integration-size");
                return json.readTree(bytes);
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw ApiError.unavailable("integration-interrupted");}
        catch(java.io.IOException e){throw ApiError.unavailable("integration-network");}
    }
}
