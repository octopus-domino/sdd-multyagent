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
    /** Separate from the implementation ref, which must stay pinned for sandbox and PR checks. */
    Map<String,String> publishDocument(UUID run,StageDocument doc){
        repository().verifyRepository();
        verifyDedicatedBase();
        String branch="sdd-docs/"+run,head=repository().ref(branch,true);
        String parent=head==null?config.baseSha():head;
        var current=tree(parent);
        if(head!=null){
            var comparison=get("/compare/"+config.baseSha()+"..."+head);
            if(!config.baseSha().equals(comparison.path("merge_base_commit").path("sha").asText()))
                throw ApiError.invalid("bpmn-document-base");
        }
        var old=StageDocument.existing(current);
        String signature=doc.signature();
        if(!signature.equals(StageDocument.signature(old))){
            // Do not overwrite foreign changes or regress a newer completed stage during a stale retry.
            if(!old.isEmpty()&&(!doc.files().keySet().containsAll(old.keySet())||
                !get("/git/commits/"+parent).path("message").asText().strip().endsWith("OpenSpec "+run+" "+StageDocument.signature(old))))
                throw ApiError.invalid("bpmn-document-conflict");
            if(current.path("tree").size()>16384)throw ApiError.invalid("bpmn-git-tree-incomplete");
            var change=mapper.createObjectNode().put("base_tree",GitHubRepository.hash(current));
            var entries=change.putArray("tree");
            doc.files().forEach((path,content)->{if(!StageDocument.blob(content).equals(old.get(path)))entries.addObject().put("path",path)
                .put("mode","100644").put("type","blob").put("content",content);});
            var commit=mapper.createObjectNode().put("message","Approved "+doc.type()+" · "+doc.digest()+"\n\nOpenSpec "+run+" "+signature)
                .put("tree",GitHubRepository.hash(post("/git/trees",change)));
            commit.putArray("parents").add(parent);
            String next=GitHubRepository.hash(post("/git/commits",commit));
            if(head==null)post("/git/refs",mapper.createObjectNode().put("ref","refs/heads/"+branch).put("sha",next));
            else request("PATCH","/git/refs/heads/"+branch,mapper.createObjectNode().put("sha",next).put("force",false),false);
            if(!next.equals(repository().ref(branch,false))||!signature.equals(StageDocument.signature(StageDocument.existing(tree(next)))))throw ApiError.unavailable("bpmn-git-ref-readback");
            head=next;
        }
        return Map.of("branch",branch,"commitSha",head,"sha256",doc.digest(),
            "url","https://github.com/"+config.repository()+"/blob/"+head+"/"+doc.path());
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
    /** Materialize the approved OpenSpec change before code generation; exact readback is mandatory. */
    public Checkout prepareOpenSpec(UUID run,UUID operation,String requestedBase,Map<String,String> files,boolean reconcile){
        repository().verifyRepository();verifyDedicatedBase();
        if(!config.baseSha().equals(requestedBase)||!requestedBase.equals(repository().ref(config.baseBranch(),false)))throw ApiError.invalid("bpmn-git-base-changed");
        String branch=repository().branch(run),head=repository().ref(branch,true);
        if(head==null){
            if(reconcile)throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
            head=checkout(run,requestedBase).headSha();
        }
        String message="SDD OpenSpec "+run+" / "+operation;
        if(requestedBase.equals(head)){
            if(reconcile)throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
            var treeRequest=mapper.createObjectNode().put("base_tree",GitHubRepository.hash(tree(head)));
            var entries=treeRequest.putArray("tree");
            files.forEach((name,content)->entries.addObject().put("path",name).put("mode","100644").put("type","blob").put("content",content));
            var body=mapper.createObjectNode().put("message",message).put("tree",GitHubRepository.hash(post("/git/trees",treeRequest)));
            body.putArray("parents").add(requestedBase);
            String next=GitHubRepository.hash(post("/git/commits",body));
            request("PATCH","/git/refs/heads/"+branch,mapper.createObjectNode().put("sha",next).put("force",false),false);
            head=next;
        }
        JsonNode commit=get("/git/commits/"+head);
        if(!head.equals(repository().ref(branch,false))||!head.equals(commit.path("sha").asText())||
            !message.equals(commit.path("message").asText())||commit.path("parents").size()!=1||
            !requestedBase.equals(commit.path("parents").path(0).path("sha").asText()))throw ApiError.unavailable("bpmn-openspec-commit-unconfirmed");
        verifyOpenSpec(head,files);
        // Everything outside the new OpenSpec directory must remain byte-identical to the base.
        Map<String,String> before=new TreeMap<>(),after=new TreeMap<>();
        for(JsonNode entry:tree(requestedBase).path("tree")){
            if(!"tree".equals(entry.path("type").asText()))before.put(entry.path("path").asText(),entry.path("mode").asText()+":"+GitHubRepository.hash(entry));
        }
        for(JsonNode entry:tree(head).path("tree")){
            String path=entry.path("path").asText();
            if(!path.startsWith("openspec/")&&!"tree".equals(entry.path("type").asText()))after.put(path,entry.path("mode").asText()+":"+GitHubRepository.hash(entry));
        }
        if(!before.equals(after))throw ApiError.invalid("bpmn-openspec-unexpected-source");
        return new Checkout(config.repository(),branch,head);
    }
    public void verifyOpenSpec(String commit,Map<String,String> expected){
        Set<String> seen=new HashSet<>();
        for(JsonNode entry:tree(commit).path("tree")){
            String path=entry.path("path").asText();
            if(!path.startsWith("openspec/")||"tree".equals(entry.path("type").asText()))continue;
            if(!expected.containsKey(path)||!seen.add(path)||!"blob".equals(entry.path("type").asText())||!"100644".equals(entry.path("mode").asText()))
                throw ApiError.invalid("bpmn-openspec-unexpected-file");
            String id=GitHubRepository.hash(entry);JsonNode blob=get("/git/blobs/"+id);
            if(!id.equals(blob.path("sha").asText())||!"base64".equals(blob.path("encoding").asText()))throw ApiError.unavailable("bpmn-openspec-blob");
            byte[] data;
            try{data=Base64.getMimeDecoder().decode(blob.path("content").asText());}catch(IllegalArgumentException ex){throw ApiError.unavailable("bpmn-openspec-blob");}
            if(data.length>BpmnOpenSpec.MAX_PROJECTION_FILE_BYTES||data.length!=blob.path("size").asInt(-1)||!Arrays.equals(data,expected.get(path).getBytes(StandardCharsets.UTF_8)))
                throw ApiError.unavailable("bpmn-openspec-content-mismatch");
        }
        if(!seen.equals(expected.keySet()))throw ApiError.unavailable("bpmn-openspec-content-mismatch");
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
