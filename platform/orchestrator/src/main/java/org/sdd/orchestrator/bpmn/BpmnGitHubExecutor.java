package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.sdd.common.*;

/** Real Git data / PR API, restricted to an explicitly admitted synthetic repository. No merge or delete operation. */
public final class BpmnGitHubExecutor {
    public enum Acceptance { REVIEW, MERGE, SINGLE_OPERATOR_PILOT }
    public record Config(String repository,long repositoryId,String baseBranch,String baseSha,Set<String> reviewers,Acceptance acceptance,boolean allowPublicSynthetic){
        public Config(String repository,long repositoryId,String baseBranch,String baseSha,Set<String> reviewers,Acceptance acceptance){
            this(repository,repositoryId,baseBranch,baseSha,reviewers,acceptance,false);
        }
        public Config{
            if(repository==null||!repository.matches("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")||repositoryId<=0||
                baseBranch==null||!baseBranch.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,80}")||!sha(baseSha)||acceptance==null)
                throw new IllegalArgumentException("Invalid GitHub admission");
            if(allowPublicSynthetic&&(!"octopus-domino/sdd-calculator-pilot".equalsIgnoreCase(repository)||repositoryId!=1492867049L))
                throw new IllegalArgumentException("Public synthetic repository not allowlisted");
            reviewers=Set.copyOf(reviewers);
            if(reviewers.isEmpty()||reviewers.size()>10||reviewers.stream().anyMatch(x->!x.matches("[A-Za-z0-9-]{1,39}")))throw new IllegalArgumentException("GitHub reviewers required");
            if(acceptance==Acceptance.SINGLE_OPERATOR_PILOT&&(!allowPublicSynthetic||!"octopus-domino/sdd-calculator-pilot".equalsIgnoreCase(repository)||repositoryId!=1492867049L||!reviewers.equals(Set.of("octopus-domino"))))
                throw new IllegalArgumentException("Single operator admission is limited to the explicit synthetic CALC repository and owner");
        }
    }
    public record Checkout(String repository,String branch,String headSha){}
    public record Pull(int number,String url,String headSha){}
    public record Review(String decision,String feedback,String headSha){}
    private final Config config;
    private final ObjectMapper mapper;
    private final String trustedPom;
    private final GitHubTransport transport;
    private GitHubRepository repository(){
        return new GitHubRepository(config,this::request);
    }
    private GitHubPullRequests pulls(){
        return new GitHubPullRequests(config,mapper,this::request,repository());
    }
    private JsonNode get(String path){return request("GET",path,null,false);}
    private JsonNode post(String path,JsonNode data){return request("POST",path,data,false);}
    public BpmnGitHubExecutor(Config config,String token,ObjectMapper mapper,String trustedPom){
        this.config = config;
        this.mapper = mapper;
        this.trustedPom = trustedPom;
        transport = new GitHubTransport(config.repository(),token,mapper);
        if(token==null||!token.matches("[!-~]{20,1024}")||trustedPom==null||trustedPom.isBlank()||trustedPom.length()>12000)
            throw new IllegalArgumentException("GitHub credential/build policy missing");
    }
    static boolean sha(String value){
        return GitHubRepository.sha(value);
    }
    static String gitFailure(String method,String path,String reason){
        return GitHubTransport.gitFailure(method,path,reason);
    }
    static String forbiddenReason(ObjectMapper mapper,byte[] response){
        return GitHubTransport.forbiddenReason(mapper,response);
    }
    JsonNode request(String method,String path,JsonNode body,boolean optional404){
        return transport.request(method,path,body,optional404);
    }
    static boolean repositoryAdmitted(Config config,JsonNode repo){
        return GitHubRepository.repositoryAdmitted(config,repo);
    }
    Config resolveBase(){
        return repository().resolveBase();
    }
    public void verifyRepository(){
        repository().verifyRepository();
    }
    public void verifyAdmission(){
        repository().verifyRepository();verifyDedicatedBase();
        if(!config.baseSha().equals(repository().ref(config.baseBranch(),false)))throw ApiError.invalid("bpmn-git-base-changed");
    }
    private GitHubPublications publications(){
        return new GitHubPublications(config,mapper,repository(),this::request,this::tree,this::verifyDedicatedBase,this::checkout);
    }
    Map<String,String> publishDocument(UUID run,StageDocument doc){
        return publications().publishDocument(run,doc);
    }
    public Checkout checkout(UUID run,String requestedBase){
        repository().verifyRepository();
        if(!config.baseSha().equals(requestedBase)||!requestedBase.equals(repository().ref(config.baseBranch(),false)))throw ApiError.invalid("bpmn-git-base-changed");
        String branch=repository().branch(run),head=repository().ref(branch,true);
        if(head==null){
            post("/git/refs",mapper.createObjectNode().put("ref","refs/heads/"+branch).put("sha",requestedBase));
            head=repository().ref(branch,false);
        }
        if(!requestedBase.equals(head))throw ApiError.invalid("bpmn-git-branch-exists");
        return new Checkout(config.repository(),branch,head);
    }
    public Checkout reconcileCheckout(UUID run,String requestedBase){
        repository().verifyRepository();
        String branch=repository().branch(run),head=repository().ref(branch,true);
        if(!config.baseSha().equals(requestedBase)||!requestedBase.equals(head)||!requestedBase.equals(repository().ref(config.baseBranch(),false)))
            throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
        return new Checkout(config.repository(),branch,head);
    }
    public Checkout prepareOpenSpec(UUID run,UUID operation,String requestedBase,Map<String,String> files,boolean reconcile){
        return publications().prepareOpenSpec(run,operation,requestedBase,files,reconcile);
    }
    public void verifyOpenSpec(String commit,Map<String,String> expected){
        publications().verifyOpenSpec(commit,expected);
    }
    boolean atBase(UUID run,String branch,String expected){
        if(!repository().branch(run).equals(branch)||!sha(expected))throw ApiError.invalid("bpmn-git-head-changed");
        repository().verifyRepository();verifyDedicatedBase();
        return expected.equals(repository().ref(branch,false));
    }
    public String reconcileCommit(UUID run,UUID operation,String branch,String expectedHead,String changes,String tests){
        repository().verifyRepository();verifyDedicatedBase();
        if(!repository().branch(run).equals(branch)||!sha(expectedHead))throw ApiError.invalid("bpmn-git-head-changed");
        String head=repository().ref(branch,false);
        JsonNode row=get("/git/commits/"+head);
        if(!head.equals(row.path("sha").asText())||!row.path("parents").isArray()||row.path("parents").size()!=1||
            !expectedHead.equals(row.path("parents").path(0).path("sha").asText())||
            !("SDD "+run+" / "+operation).equals(row.path("message").asText())||!artifacts(changes,tests).equals(readFiles(head)))
            throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
        return head;
    }
    static final String WEB_ROOT="src/main/resources/static/", UI_TEST="src/test/browser/ui.json";
    static boolean sourcePath(String path){
        if(path==null||path.length()>160)return false;
        if(UI_TEST.equals(path))return true;
        if(!path.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,79}(/[A-Za-z0-9][A-Za-z0-9_.-]{0,79})*"))return false;
        return path.startsWith(WEB_ROOT)&&path.matches(".*\\.(html|css|js)")||
            path.matches("src/(main|test)/java/.+\\.java");
    }
    static void validateBuild(Map<String,String> files){
        boolean web=files.keySet().stream().anyMatch(x->x.startsWith(WEB_ROOT));
        if(web!=files.containsKey(UI_TEST)||web&&!files.containsKey(WEB_ROOT+"index.html")||
            files.keySet().stream().noneMatch(x->x.startsWith("src/main/java/"))||
            files.keySet().stream().noneMatch(x->x.startsWith("src/test/java/")))
            throw ApiError.invalid("bpmn-git-build-policy");
    }
    private Map<String,String> artifacts(String changes,String tests){
        try{
            Map<String,String> files=new TreeMap<>();Set<String> folded=new HashSet<>();
            for(var item:List.of(Map.entry("code",changes),Map.entry("automated-tests",tests))){
                JsonNode a=mapper.readTree(item.getValue());
                if(!item.getKey().equals(a.path("stepId").asText())||!a.path("files").isObject()||a.path("files").isEmpty())throw ApiError.invalid("bpmn-git-artifact");
                var iter=a.path("files").fields();while(iter.hasNext()){
                    var file=iter.next();String name=file.getKey();
                    String prefix=item.getKey().equals("code")?"src/main/":"src/test/";
                    if(!sourcePath(name)||!name.startsWith(prefix)||!file.getValue().isTextual()||file.getValue().asText().isBlank()||
                        !folded.add(name.toLowerCase(Locale.ROOT)))throw ApiError.invalid("bpmn-git-file");
                    Input.rejectKeyMaterial(file.getValue().asText());files.put(name,file.getValue().asText());
                }
            }
            validateBuild(files);files.put("pom.xml",trustedPom);
            if(files.size()>8192||files.values().stream().mapToLong(Input::utf8Bytes).sum()>(32<<20))throw ApiError.invalid("bpmn-git-file-limit");
            return files;
        }catch(java.io.IOException invalid){throw ApiError.invalid("bpmn-git-artifact");}
    }
    private JsonNode tree(String commit){
        if(!sha(commit))throw ApiError.invalid("bpmn-git-sha");
        JsonNode row=get("/git/commits/"+commit);
        if(!commit.equals(row.path("sha").asText()))throw ApiError.unavailable("bpmn-git-commit-readback");
        String tree=GitHubRepository.hash(row.path("tree"));
        JsonNode data=get("/git/trees/"+tree+"?recursive=1");
        if(!tree.equals(data.path("sha").asText())||data.path("truncated").asBoolean(true)||!data.path("tree").isArray()||data.path("tree").size()>16384)
            throw ApiError.unavailable("bpmn-git-tree-incomplete");
        return data;
    }
    private void verifyDedicatedBase(){
        for(JsonNode entry:tree(config.baseSha()).path("tree")){
            String path=entry.path("path").asText();
            if(path.equals("src")||path.startsWith("src/")||path.equals("pom.xml")||path.equals(".github")||path.startsWith(".github/")||path.equals("openspec")||path.startsWith("openspec/"))
                throw ApiError.invalid("bpmn-git-base-not-empty");
        }
    }
    public String commit(UUID run,UUID operation,String branch,String expectedHead,String changes,String tests){
        repository().verifyRepository();verifyDedicatedBase();
        if(!repository().branch(run).equals(branch)||!sha(expectedHead)||!expectedHead.equals(repository().ref(branch,false)))throw ApiError.invalid("bpmn-git-head-changed");
        Map<String,String> files=artifacts(changes,tests);
        JsonNode current=tree(expectedHead);
        ObjectNode treeRequest=mapper.createObjectNode().put("base_tree",GitHubRepository.hash(current));
        var entries=treeRequest.putArray("tree");
        for(var entry:current.path("tree")){
            String path=entry.path("path").asText();
            if(sourcePath(path)&&!files.containsKey(path))entries.addObject().put("path",path).put("mode","100644").put("type","blob").putNull("sha");
        }
        files.forEach((name,content)->entries.addObject().put("path",name).put("mode","100644").put("type","blob").put("content",content));
        String nextTree=GitHubRepository.hash(post("/git/trees",treeRequest));
        var commitRequest=mapper.createObjectNode().put("message","SDD "+run+" / "+operation).put("tree",nextTree);
        commitRequest.putArray("parents").add(expectedHead);
        String next=GitHubRepository.hash(post("/git/commits",commitRequest));
        request("PATCH","/git/refs/heads/"+branch,mapper.createObjectNode().put("sha",next).put("force",false),false);
        if(!next.equals(repository().ref(branch,false)))throw ApiError.unavailable("bpmn-git-ref-readback");
        if(!files.equals(readFiles(next)))throw ApiError.unavailable("bpmn-git-content-readback");
        return next;
    }
    /** Exact files for the admitted commit, not a local mutable checkout. */
    public Map<String,String> readFiles(String commit){
        Map<String,String> files=new TreeMap<>();
        for(var entry:tree(commit).path("tree")){
            String path=entry.path("path").asText();
            if(!sourcePath(path)&&!path.equals("pom.xml")){
                if(path.startsWith("src/")&&!"tree".equals(entry.path("type").asText()))throw ApiError.invalid("bpmn-git-unexpected-source");
                continue;
            }
            if(!"blob".equals(entry.path("type").asText())||!"100644".equals(entry.path("mode").asText()))throw ApiError.invalid("bpmn-git-file-mode");
            String id=GitHubRepository.hash(entry);JsonNode blob=get("/git/blobs/"+id);
            if(!id.equals(blob.path("sha").asText())||!"base64".equals(blob.path("encoding").asText()))throw ApiError.unavailable("bpmn-git-blob");
            byte[] data;
            try{data=Base64.getMimeDecoder().decode(blob.path("content").asText());}catch(IllegalArgumentException ex){throw ApiError.unavailable("bpmn-git-blob");}
            if(data.length!=blob.path("size").asInt(-1))throw ApiError.invalid("bpmn-git-file-limit");
            String text=new String(data,StandardCharsets.UTF_8);
            if(!Arrays.equals(data,text.getBytes(StandardCharsets.UTF_8)))throw ApiError.invalid("bpmn-git-file-encoding");
            files.put(path,text);
        }
        validateBuild(files);
        if(!trustedPom.equals(files.get("pom.xml"))||files.size()>8192||files.values().stream().mapToLong(Input::utf8Bytes).sum()>(32<<20))
            throw ApiError.invalid("bpmn-git-build-policy");
        return Map.copyOf(files);
    }
    public Pull upsert(UUID run,String taskId,String branch,String head){
        return pulls().upsert(run,taskId,branch,head);
    }
    public Pull reconcilePull(UUID run,String taskId,String branch,String head){
        return pulls().reconcilePull(run,taskId,branch,head);
    }
    static String checkedBody(UUID run,String taskId,String head,String codeSha,String testsSha,String receipt){
        return GitHubPullRequests.checkedBody(run,taskId,head,codeSha,testsSha,receipt);
    }
    public Pull upsertChecked(UUID run,String taskId,String branch,String head,String codeSha,String testsSha,String receipt,boolean reconcile){
        return pulls().upsertChecked(run,taskId,branch,head,codeSha,testsSha,receipt,reconcile);
    }
    static Review pilotDecision(Config config,JsonNode pr,List<JsonNode> comments,String head){
        return GitHubPullRequests.pilotDecision(config,pr,comments,head);
    }
    public Review review(UUID run,int number,String head){
        return pulls().review(run,number,head);
    }
}
