package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.sdd.common.*;

/** GitHub HTTP boundary. Reject redirects and never expose upstream error bodies. */
final class GitHubTransport {
    private static final HttpClient http=HttpClient.newBuilder().proxy(ProxySelector.of(null)).followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
    private final String base;
    private final String token;
    private final ObjectMapper mapper;

    GitHubTransport(String repository, String token, ObjectMapper mapper) {
        this.base = "https://api.github.com/repos/" + repository;
        this.token = token;
        this.mapper = mapper;
    }
    // Expose only an allowlisted operation and status, never a GitHub body, URL or credential.
    static String gitFailure(String method,String path,String reason){
        String step=switch(path){
            case "" -> "repo";
            case "/git/trees" -> "tree";
            case "/git/commits" -> "commit";
            case "/git/refs" -> "create";
            default -> "PATCH".equals(method)?"update":"GET".equals(method)?"read":"write";
        };
        return "bpmn-git-api-"+step+"-"+reason;
    }
    static String forbiddenReason(ObjectMapper mapper,byte[] response){
        if(response.length<8192)try{
            String reason=mapper.readTree(response).path("message").asText("");
            if(reason.startsWith("Resource not accessible by personal access token")||
                reason.startsWith("Resource not accessible by integration"))return "permission";
            if(reason.toLowerCase(Locale.ROOT).contains("rate limit"))return "limit";
        }catch(java.io.IOException|RuntimeException ignored){ /* Never expose the upstream error. */ }
        return "403";
    }
    JsonNode request(String method,String path,JsonNode body,boolean optional404){
        if(!path.isEmpty()&&!path.startsWith("/")||(path.contains("..")&&!path.matches("/compare/[a-f0-9]{40}[.]{3}[a-f0-9]{40}"))||path.contains("#")||path.contains("\\"))throw ApiError.invalid("bpmn-git-path");
        try{
            var b=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(25))
                .header("Accept","application/vnd.github+json").header("X-GitHub-Api-Version","2022-11-28")
                .header("Authorization","Bearer "+token).header("User-Agent","SDD-local-synthetic");
            if(body==null)b.method(method,HttpRequest.BodyPublishers.noBody());else b.header("Content-Type","application/json").method(method,HttpRequest.BodyPublishers.ofString(body.toString()));
            var response=http.send(b.build(),HttpResponse.BodyHandlers.ofInputStream());
            try(InputStream in=response.body()){
                byte[] raw=in.readNBytes((48<<20)+1);
                if(response.statusCode()==404&&optional404)return null;
                int status=response.statusCode();
                if(status<200||status>=300){
                    boolean limited=status==429||status==403&&("0".equals(response.headers().firstValue("X-RateLimit-Remaining").orElse(""))
                        ||response.headers().firstValue("Retry-After").isPresent());
                    throw ApiError.unavailable(gitFailure(method,path,limited?"limit":status==403?forbiddenReason(mapper,raw):Integer.toString(status)));
                }
                if(raw.length>(48<<20))throw ApiError.unavailable(gitFailure(method,path,"large"));
                JsonNode result=mapper.readTree(raw);if(result==null)throw ApiError.unavailable("bpmn-git-response");return result;
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw ApiError.unavailable("bpmn-git-interrupted");}
        catch(HttpTimeoutException e){throw ApiError.unavailable(gitFailure(method,path,"timeout"));}
        catch(javax.net.ssl.SSLException e){throw ApiError.unavailable(gitFailure(method,path,"tls"));}
        catch(java.io.IOException e){throw ApiError.unavailable(gitFailure(method,path,"network"));}
    }
}
