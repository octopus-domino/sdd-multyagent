package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.net.URI;
import java.net.ProxySelector;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;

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
    private final Config config;private final String token;private final ObjectMapper mapper;private final String trustedPom;
    private static final HttpClient http=HttpClient.newBuilder().proxy(ProxySelector.of(null)).followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
    private final String base;
    public BpmnGitHubExecutor(Config config,String token,ObjectMapper mapper,String trustedPom){
        this.config=config;this.token=token;this.mapper=mapper;this.trustedPom=trustedPom;base="https://api.github.com/repos/"+config.repository();
        if(token==null||!token.matches("[!-~]{20,1024}")||trustedPom==null||trustedPom.isBlank()||trustedPom.length()>12000)
            throw new IllegalArgumentException("GitHub credential/build policy missing");
    }
    static boolean sha(String value){return value!=null&&value.matches("[a-f0-9]{40}");}
    private static String hash(JsonNode row){String s=row.path("sha").asText();if(!sha(s))throw ApiError.unavailable("bpmn-git-sha");return s;}
    private String enc(String value){return URLEncoder.encode(value,StandardCharsets.UTF_8);}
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
                byte[] raw=in.readNBytes(2097153);
                if(response.statusCode()==404&&optional404)return null;
                int status=response.statusCode();
                if(status<200||status>=300){
                    boolean limited=status==429||status==403&&("0".equals(response.headers().firstValue("X-RateLimit-Remaining").orElse(""))
                        ||response.headers().firstValue("Retry-After").isPresent());
                    throw ApiError.unavailable(gitFailure(method,path,limited?"limit":status==403?forbiddenReason(mapper,raw):Integer.toString(status)));
                }
                if(raw.length>2097152)throw ApiError.unavailable(gitFailure(method,path,"large"));
                JsonNode result=mapper.readTree(raw);if(result==null)throw ApiError.unavailable("bpmn-git-response");return result;
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw ApiError.unavailable("bpmn-git-interrupted");}
        catch(HttpTimeoutException e){throw ApiError.unavailable(gitFailure(method,path,"timeout"));}
        catch(javax.net.ssl.SSLException e){throw ApiError.unavailable(gitFailure(method,path,"tls"));}
        catch(java.io.IOException e){throw ApiError.unavailable(gitFailure(method,path,"network"));}
    }
    private JsonNode get(String path){return request("GET",path,null,false);}
    private JsonNode post(String path,JsonNode data){return request("POST",path,data,false);}
    /** Fail closed on unknown visibility, changed repository identity or archived state. */
    static boolean repositoryAdmitted(Config config,JsonNode repo){
        return repo.path("id").asLong(-1)==config.repositoryId()&&config.repository().equalsIgnoreCase(repo.path("full_name").asText())
            &&repo.path("private").isBoolean()&&repo.path("archived").isBoolean()&&!repo.path("archived").asBoolean()
            &&(repo.path("private").asBoolean()||config.allowPublicSynthetic());
    }
    /** Resolve immutable Git coordinates on the server. No user-supplied URL or Git credentials. */
    Config resolveBase(){
        JsonNode repo=get("");
        var resolved=new Config(config.repository(),repo.path("id").asLong(-1),config.baseBranch(),
            ref(config.baseBranch(),false),config.reviewers(),config.acceptance(),false);
        if(!repositoryAdmitted(resolved,repo))throw ApiError.invalid("bpmn-git-repository-not-admitted");
        return resolved;
    }
    public void verifyRepository(){
        if(!repositoryAdmitted(config,get("")))throw ApiError.invalid("bpmn-git-repository-not-admitted");
    }
    private String branch(UUID run){return "sdd/"+run.toString();}
    public void verifyAdmission(){
        verifyRepository();verifyDedicatedBase();
        if(!config.baseSha().equals(ref(config.baseBranch(),false)))throw ApiError.invalid("bpmn-git-base-changed");
    }
    private String ref(String branch,boolean optional){
        var value=request("GET","/git/ref/heads/"+branch,null,optional);
        if(value==null)return null;
        if(!("refs/heads/"+branch).equals(value.path("ref").asText()))throw ApiError.unavailable("bpmn-git-ref");
        return hash(value.path("object"));
    }
    /** Separate from the implementation ref, which must stay pinned for sandbox and PR checks. */
    Map<String,String> publishDocument(UUID run,StageDocument doc){
        verifyRepository();
        verifyDedicatedBase();
        String branch="sdd-docs/"+run,head=ref(branch,true);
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
            if(current.path("tree").size()>495)throw ApiError.invalid("bpmn-git-tree-incomplete");
            var change=mapper.createObjectNode().put("base_tree",hash(current));
            var entries=change.putArray("tree");
            doc.files().forEach((path,content)->{if(!StageDocument.blob(content).equals(old.get(path)))entries.addObject().put("path",path)
                .put("mode","100644").put("type","blob").put("content",content);});
            var commit=mapper.createObjectNode().put("message","Approved "+doc.type()+" · "+doc.digest()+"\n\nOpenSpec "+run+" "+signature)
                .put("tree",hash(post("/git/trees",change)));
            commit.putArray("parents").add(parent);
            String next=hash(post("/git/commits",commit));
            if(head==null)post("/git/refs",mapper.createObjectNode().put("ref","refs/heads/"+branch).put("sha",next));
            else request("PATCH","/git/refs/heads/"+branch,mapper.createObjectNode().put("sha",next).put("force",false),false);
            if(!next.equals(ref(branch,false))||!signature.equals(StageDocument.signature(StageDocument.existing(tree(next)))))throw ApiError.unavailable("bpmn-git-ref-readback");
            head=next;
        }
        return Map.of("branch",branch,"commitSha",head,"sha256",doc.digest(),
            "url","https://github.com/"+config.repository()+"/blob/"+head+"/"+doc.path());
    }
    public Checkout checkout(UUID run,String requestedBase){
        verifyRepository();
        if(!config.baseSha().equals(requestedBase)||!requestedBase.equals(ref(config.baseBranch(),false)))throw ApiError.invalid("bpmn-git-base-changed");
        String branch=branch(run),head=ref(branch,true);
        if(head==null){
            post("/git/refs",mapper.createObjectNode().put("ref","refs/heads/"+branch).put("sha",requestedBase));
            head=ref(branch,false);
        }
        if(!requestedBase.equals(head))throw ApiError.invalid("bpmn-git-branch-exists");
        return new Checkout(config.repository(),branch,head);
    }
    public Checkout reconcileCheckout(UUID run,String requestedBase){
        verifyRepository();
        String branch=branch(run),head=ref(branch,true);
        if(!config.baseSha().equals(requestedBase)||!requestedBase.equals(head)||!requestedBase.equals(ref(config.baseBranch(),false)))
            throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
        return new Checkout(config.repository(),branch,head);
    }
    /** Materialize the approved OpenSpec change before code generation; exact readback is mandatory. */
    public Checkout prepareOpenSpec(UUID run,UUID operation,String requestedBase,Map<String,String> files,boolean reconcile){
        verifyRepository();verifyDedicatedBase();
        if(!config.baseSha().equals(requestedBase)||!requestedBase.equals(ref(config.baseBranch(),false)))throw ApiError.invalid("bpmn-git-base-changed");
        String branch=branch(run),head=ref(branch,true);
        if(head==null){
            if(reconcile)throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
            head=checkout(run,requestedBase).headSha();
        }
        String message="SDD OpenSpec "+run+" / "+operation;
        if(requestedBase.equals(head)){
            if(reconcile)throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
            var treeRequest=mapper.createObjectNode().put("base_tree",hash(tree(head)));
            var entries=treeRequest.putArray("tree");
            files.forEach((name,content)->entries.addObject().put("path",name).put("mode","100644").put("type","blob").put("content",content));
            var body=mapper.createObjectNode().put("message",message).put("tree",hash(post("/git/trees",treeRequest)));
            body.putArray("parents").add(requestedBase);
            String next=hash(post("/git/commits",body));
            request("PATCH","/git/refs/heads/"+branch,mapper.createObjectNode().put("sha",next).put("force",false),false);
            head=next;
        }
        JsonNode commit=get("/git/commits/"+head);
        if(!head.equals(ref(branch,false))||!head.equals(commit.path("sha").asText())||
            !message.equals(commit.path("message").asText())||commit.path("parents").size()!=1||
            !requestedBase.equals(commit.path("parents").path(0).path("sha").asText()))throw ApiError.unavailable("bpmn-openspec-commit-unconfirmed");
        verifyOpenSpec(head,files);
        // Everything outside the new OpenSpec directory must remain byte-identical to the base.
        Map<String,String> before=new TreeMap<>(),after=new TreeMap<>();
        for(JsonNode entry:tree(requestedBase).path("tree")){
            if(!"tree".equals(entry.path("type").asText()))before.put(entry.path("path").asText(),entry.path("mode").asText()+":"+hash(entry));
        }
        for(JsonNode entry:tree(head).path("tree")){
            String path=entry.path("path").asText();
            if(!path.startsWith("openspec/")&&!"tree".equals(entry.path("type").asText()))after.put(path,entry.path("mode").asText()+":"+hash(entry));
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
            String id=hash(entry);JsonNode blob=get("/git/blobs/"+id);
            if(!id.equals(blob.path("sha").asText())||!"base64".equals(blob.path("encoding").asText()))throw ApiError.unavailable("bpmn-openspec-blob");
            byte[] data;
            try{data=Base64.getMimeDecoder().decode(blob.path("content").asText());}catch(IllegalArgumentException ex){throw ApiError.unavailable("bpmn-openspec-blob");}
            if(data.length>BpmnOpenSpec.MAX_PROJECTION_FILE_BYTES||data.length!=blob.path("size").asInt(-1)||!Arrays.equals(data,expected.get(path).getBytes(StandardCharsets.UTF_8)))
                throw ApiError.unavailable("bpmn-openspec-content-mismatch");
        }
        if(!seen.equals(expected.keySet()))throw ApiError.unavailable("bpmn-openspec-content-mismatch");
    }
    boolean atBase(UUID run,String branch,String expected){
        if(!branch(run).equals(branch)||!sha(expected))throw ApiError.invalid("bpmn-git-head-changed");
        verifyRepository();verifyDedicatedBase();
        return expected.equals(ref(branch,false));
    }
    public String reconcileCommit(UUID run,UUID operation,String branch,String expectedHead,String changes,String tests){
        verifyRepository();verifyDedicatedBase();
        if(!branch(run).equals(branch)||!sha(expectedHead))throw ApiError.invalid("bpmn-git-head-changed");
        String head=ref(branch,false);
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
                        Input.utf8Bytes(file.getValue().asText())>32768||!folded.add(name.toLowerCase(Locale.ROOT)))throw ApiError.invalid("bpmn-git-file");
                    Input.rejectKeyMaterial(file.getValue().asText());files.put(name,file.getValue().asText());
                }
            }
            validateBuild(files);files.put("pom.xml",trustedPom);
            if(files.size()>32||files.values().stream().mapToInt(Input::utf8Bytes).sum()>160000)throw ApiError.invalid("bpmn-git-file-limit");
            return files;
        }catch(java.io.IOException invalid){throw ApiError.invalid("bpmn-git-artifact");}
    }
    private JsonNode tree(String commit){
        if(!sha(commit))throw ApiError.invalid("bpmn-git-sha");
        JsonNode row=get("/git/commits/"+commit);
        if(!commit.equals(row.path("sha").asText()))throw ApiError.unavailable("bpmn-git-commit-readback");
        String tree=hash(row.path("tree"));
        JsonNode data=get("/git/trees/"+tree+"?recursive=1");
        if(!tree.equals(data.path("sha").asText())||data.path("truncated").asBoolean(true)||!data.path("tree").isArray()||data.path("tree").size()>500)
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
        verifyRepository();verifyDedicatedBase();
        if(!branch(run).equals(branch)||!sha(expectedHead)||!expectedHead.equals(ref(branch,false)))throw ApiError.invalid("bpmn-git-head-changed");
        Map<String,String> files=artifacts(changes,tests);
        JsonNode current=tree(expectedHead);
        ObjectNode treeRequest=mapper.createObjectNode().put("base_tree",hash(current));
        var entries=treeRequest.putArray("tree");
        for(var entry:current.path("tree")){
            String path=entry.path("path").asText();
            if(sourcePath(path)&&!files.containsKey(path))entries.addObject().put("path",path).put("mode","100644").put("type","blob").putNull("sha");
        }
        files.forEach((name,content)->entries.addObject().put("path",name).put("mode","100644").put("type","blob").put("content",content));
        String nextTree=hash(post("/git/trees",treeRequest));
        var commitRequest=mapper.createObjectNode().put("message","SDD "+run+" / "+operation).put("tree",nextTree);
        commitRequest.putArray("parents").add(expectedHead);
        String next=hash(post("/git/commits",commitRequest));
        request("PATCH","/git/refs/heads/"+branch,mapper.createObjectNode().put("sha",next).put("force",false),false);
        if(!next.equals(ref(branch,false)))throw ApiError.unavailable("bpmn-git-ref-readback");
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
            String id=hash(entry);JsonNode blob=get("/git/blobs/"+id);
            if(!id.equals(blob.path("sha").asText())||!"base64".equals(blob.path("encoding").asText()))throw ApiError.unavailable("bpmn-git-blob");
            byte[] data;
            try{data=Base64.getMimeDecoder().decode(blob.path("content").asText());}catch(IllegalArgumentException ex){throw ApiError.unavailable("bpmn-git-blob");}
            if(data.length>32768||data.length!=blob.path("size").asInt(-1))throw ApiError.invalid("bpmn-git-file-limit");
            String text=new String(data,StandardCharsets.UTF_8);
            if(!Arrays.equals(data,text.getBytes(StandardCharsets.UTF_8)))throw ApiError.invalid("bpmn-git-file-encoding");
            files.put(path,text);
        }
        validateBuild(files);
        if(!trustedPom.equals(files.get("pom.xml"))||files.size()>32||files.values().stream().mapToInt(Input::utf8Bytes).sum()>160000)
            throw ApiError.invalid("bpmn-git-build-policy");
        return Map.copyOf(files);
    }
    private JsonNode pr(UUID run,int number,String head){
        if(number<=0||!sha(head))throw ApiError.invalid("bpmn-git-pr");
        JsonNode row=get("/pulls/"+number);
        if(row.path("number").asInt(-1)!=number||row.path("head").path("repo").path("id").asLong(-1)!=config.repositoryId()
            ||row.path("base").path("repo").path("id").asLong(-1)!=config.repositoryId()||!branch(run).equals(row.path("head").path("ref").asText())
            ||!config.baseBranch().equals(row.path("base").path("ref").asText())||!head.equals(row.path("head").path("sha").asText()))
            throw ApiError.invalid("bpmn-git-pr-head-changed");
        return row;
    }
    public Pull upsert(UUID run,String taskId,String branch,String head){return upsert(run,taskId,branch,head,false);}
    public Pull reconcilePull(UUID run,String taskId,String branch,String head){return upsert(run,taskId,branch,head,true);}
    private Pull upsert(UUID run,String taskId,String branch,String head,boolean reconcile){
        verifyRepository();Input.identifier(taskId);
        if(!branch(run).equals(branch)||!head.equals(ref(branch,false)))throw ApiError.invalid("bpmn-git-head-changed");
        String owner=config.repository().split("/")[0];
        JsonNode list=get("/pulls?state=all&head="+enc(owner+":"+branch)+"&base="+enc(config.baseBranch())+"&per_page=100");
        if(!list.isArray()||list.size()>1)throw ApiError.unavailable("bpmn-git-pr-ambiguous");
        int number;
        if(list.isEmpty()){
            if(reconcile)throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
            var body=mapper.createObjectNode().put("title","SDD: "+taskId).put("head",branch).put("base",config.baseBranch())
                .put("body","SDD-RUN:"+run+"\nKaneo: "+taskId);
            number=post("/pulls",body).path("number").asInt(-1);
        }else number=list.get(0).path("number").asInt(-1);
        JsonNode row=pr(run,number,head);
        if(!"open".equals(row.path("state").asText())||!row.path("body").asText("").equals("SDD-RUN:"+run+"\nKaneo: "+taskId))throw ApiError.invalid("bpmn-git-pr-not-open");
        return new Pull(number,"https://github.com/"+config.repository()+"/pull/"+number,head);
    }
    /** V4 publication body is constructed from verified runtime facts, not model claims. */
    static String checkedBody(UUID run,String taskId,String head,String codeSha,String testsSha,String receipt){
        Input.identifier(taskId);
        if(!sha(head)||!codeSha.matches("[a-f0-9]{64}")||!testsSha.matches("[a-f0-9]{64}"))throw ApiError.invalid("bpmn-git-checked-body");
        try{UUID.fromString(receipt);}catch(RuntimeException invalid){throw ApiError.invalid("bpmn-git-checked-body");}
        return "SDD-RUN:"+run+"\nKaneo: "+taskId+"\n\n## Проверенный комплект разработчика\n"+
            "- Commit: "+head+"\n- Code artifact SHA-256: "+codeSha+"\n- Tests artifact SHA-256: "+testsSha+
            "\n- Sandbox: PASS\n- Receipt: "+receipt+"\n\nOpenSpec: openspec/changes/"+BpmnOpenSpec.changeId(run)+
            "\n\nСлияние и независимые решения выполняются отдельно.";
    }
    public Pull upsertChecked(UUID run,String taskId,String branch,String head,String codeSha,String testsSha,String receipt,boolean reconcile){
        verifyRepository();String expected=checkedBody(run,taskId,head,codeSha,testsSha,receipt);
        if(!branch(run).equals(branch)||!head.equals(ref(branch,false)))throw ApiError.invalid("bpmn-git-head-changed");
        String owner=config.repository().split("/")[0];
        JsonNode list=get("/pulls?state=all&head="+enc(owner+":"+branch)+"&base="+enc(config.baseBranch())+"&per_page=100");
        if(!list.isArray()||list.size()>1)throw ApiError.unavailable("bpmn-git-pr-ambiguous");
        int number;
        if(list.isEmpty()){
            if(reconcile)throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
            number=post("/pulls",mapper.createObjectNode().put("title","SDD: "+taskId).put("head",branch).put("base",config.baseBranch()).put("body",expected)).path("number").asInt(-1);
        }else number=list.get(0).path("number").asInt(-1);
        JsonNode row=pr(run,number,head);
        if(!"open".equals(row.path("state").asText()))throw ApiError.invalid("bpmn-git-pr-not-open");
        String old=row.path("body").asText("");
        if(!expected.equals(old)){
            String[] lines=old.split("\n",-1);
            boolean ours=false;
            if(lines.length>=9&&lines[0].equals("SDD-RUN:"+run)&&lines[1].equals("Kaneo: "+taskId)&&
                lines[4].startsWith("- Commit: ")&&lines[5].startsWith("- Code artifact SHA-256: ")&&
                lines[6].startsWith("- Tests artifact SHA-256: ")&&lines[8].startsWith("- Receipt: ")){
                try{ours=old.equals(checkedBody(run,taskId,lines[4].substring("- Commit: ".length()),lines[5].substring("- Code artifact SHA-256: ".length()),
                    lines[6].substring("- Tests artifact SHA-256: ".length()),lines[8].substring("- Receipt: ".length())));}
                catch(RuntimeException ignored){ours=false;}
            }
            if(reconcile||!ours)throw ApiError.unavailable("bpmn-git-pr-body-conflict");
            request("PATCH","/pulls/"+number,mapper.createObjectNode().put("body",expected),false);
            row=pr(run,number,head);
        }
        if(!"open".equals(row.path("state").asText())||!expected.equals(row.path("body").asText("")))throw ApiError.unavailable("bpmn-git-pr-body-unconfirmed");
        return new Pull(number,"https://github.com/"+config.repository()+"/pull/"+number,head);
    }
    private List<JsonNode> pages(String path){
        List<JsonNode> rows=new ArrayList<>();
        for(int p=1;p<=10;p++){
            JsonNode batch=get(path+(path.contains("?")?"&":"?")+"per_page=100&page="+p);
            if(!batch.isArray())throw ApiError.unavailable("bpmn-git-list");
            batch.forEach(rows::add);if(batch.size()<100)return List.copyOf(rows);
        }throw ApiError.unavailable("bpmn-git-list-incomplete");
    }
    /** Explicit owner decision in a public synthetic pilot; not an independent GitHub review. */
    static Review pilotDecision(Config config,JsonNode pr,List<JsonNode> comments,String head){
        if(config.acceptance()!=Acceptance.SINGLE_OPERATOR_PILOT||!sha(head))throw ApiError.invalid("bpmn-git-pilot-mode");
        if(!"open".equals(pr.path("state").asText())||pr.path("merged").asBoolean(false))
            return new Review("WAITING","Учебный PR должен оставаться открытым; слияние не требуется.",head);
        String accept="SDD-PILOT ACCEPT "+head;
        String rework="SDD-PILOT REWORK "+head;
        JsonNode latest=null;String decision="",feedback="";
        for(JsonNode row:comments){
            if(!config.reviewers().contains(row.path("user").path("login").asText())||
                !"OWNER".equals(row.path("author_association").asText())||!row.path("id").isIntegralNumber()||row.path("id").asLong()<=0||
                !row.path("body").isTextual())continue;
            String body=row.path("body").asText().replace("\r\n","\n").strip();
            String candidate="",details="";
            if(body.equals(accept))candidate="APPROVE";
            else if(body.startsWith(rework+"\n")&&!body.substring(rework.length()+1).isBlank()){
                candidate="REWORK";details=body.substring(rework.length()+1).strip();
            }
            if(candidate.isEmpty()||latest!=null&&row.path("id").asLong()<=latest.path("id").asLong())continue;
            latest=row;decision=candidate;feedback=details;
        }
        if(latest==null)return new Review("WAITING","Ожидается явное решение владельца в комментарии PR: "+accept+" либо "+rework+" с замечаниями на следующей строке. Это учебная приёмка, не независимое ревью.",head);
        if(feedback.length()>7600)throw ApiError.invalid("bpmn-git-feedback-limit");
        Input.rejectKeyMaterial(feedback);
        String label="Учебное решение владельца, НЕ независимое ревью; GitHub comment "+latest.path("id").asLong()+"; commit "+head+".";
        return new Review(decision,feedback.isBlank()?label:label+"\n"+feedback,head);
    }
    public Review review(UUID run,int number,String head){
        verifyRepository();JsonNode pr=pr(run,number,head);
        if(config.acceptance()==Acceptance.SINGLE_OPERATOR_PILOT)
            return pilotDecision(config,pr,pages("/issues/"+number+"/comments"),head);
        String author=pr.path("user").path("login").asText("");
        Map<String,JsonNode> latest=new HashMap<>();
        for(var review:pages("/pulls/"+number+"/reviews")){
            String reviewer=review.path("user").path("login").asText("");
            if(reviewer.equalsIgnoreCase(author)||!config.reviewers().contains(reviewer)||!head.equals(review.path("commit_id").asText()))continue;
            String state=review.path("state").asText();
            if(!Set.of("APPROVED","CHANGES_REQUESTED","DISMISSED").contains(state))continue;
            var old=latest.get(reviewer);
            if(old==null||review.path("id").asLong()>old.path("id").asLong())latest.put(reviewer,review);
        }
        List<JsonNode> rejected=latest.values().stream().filter(x->"CHANGES_REQUESTED".equals(x.path("state").asText())).toList();
        if(!rejected.isEmpty()){
            Set<Long> reviewIds=new HashSet<>();StringBuilder feedback=new StringBuilder();
            for(var row:rejected){reviewIds.add(row.path("id").asLong());feedback.append(row.path("body").asText("")).append('\n');}
            for(var comment:pages("/pulls/"+number+"/comments"))if(reviewIds.contains(comment.path("pull_request_review_id").asLong()))
                feedback.append(comment.path("path").asText()).append(':').append(comment.path("line").asText()).append(' ').append(comment.path("body").asText()).append('\n');
            String result=feedback.toString().strip();if(result.isBlank())result="GitHub: запрошены изменения; откройте PR.";
            if(result.length()>8000)throw ApiError.invalid("bpmn-git-feedback-limit");
            return new Review("REWORK",result,head);
        }
        boolean all=config.reviewers().stream().allMatch(name->latest.containsKey(name)&&"APPROVED".equals(latest.get(name).path("state").asText()));
        if(!all)return new Review("WAITING","Ожидаются независимые решения по текущему коммиту.",head);
        if(config.acceptance()==Acceptance.MERGE&&!pr.path("merged").asBoolean(false))return new Review("WAITING","Ожидается ручное слияние PR.",head);
        if(config.acceptance()==Acceptance.MERGE&&!sha(pr.path("merge_commit_sha").asText()))throw ApiError.unavailable("bpmn-git-merge-evidence");
        if(!"open".equals(pr.path("state").asText())&&!pr.path("merged").asBoolean(false))return new Review("WAITING","PR закрыт без подтверждённого слияния.",head);
        return new Review("APPROVE","GitHub: независимые решения по "+head+" подтверждены.",head);
    }
}
