package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.bpmn.BpmnGitHubExecutor.*;
import static org.sdd.orchestrator.bpmn.GitHubRepository.sha;

/** Publish approved documents and OpenSpec. Verify file contents and ref readback. */
record GitHubPublications(Config config, ObjectMapper mapper, GitHubRepository repository, GitHubRequests requests,
                          java.util.function.Function<String,JsonNode> treeReader, Runnable checkBase,
                          java.util.function.BiFunction<UUID,String,Checkout> checkoutBranch) {
    /** Separate from the implementation ref, which must stay pinned for sandbox and PR checks. */
    Map<String,String> publishDocument(UUID run,StageDocument doc){
        repository.verifyRepository();
        checkBase.run();
        String branch="sdd-docs/"+run,head=repository.ref(branch,true);
        String parent=head==null?config.baseSha():head;
        var current=treeReader.apply(parent);
        if(head!=null){
            var comparison=requests.get("/compare/"+config.baseSha()+"..."+head);
            if(!config.baseSha().equals(comparison.path("merge_base_commit").path("sha").asText()))
                throw ApiError.invalid("bpmn-document-base");
        }
        var old=StageDocument.existing(current);
        String signature=doc.signature();
        if(!signature.equals(StageDocument.signature(old))){
            // Do not overwrite foreign changes or regress a newer completed stage during a stale retry.
            if(!old.isEmpty()&&(!doc.files().keySet().containsAll(old.keySet())||
                !requests.get("/git/commits/"+parent).path("message").asText().strip().endsWith("OpenSpec "+run+" "+StageDocument.signature(old))))
                throw ApiError.invalid("bpmn-document-conflict");
            if(current.path("tree").size()>16384)throw ApiError.invalid("bpmn-git-tree-incomplete");
            var change=mapper.createObjectNode().put("base_tree",GitHubRepository.hash(current));
            var entries=change.putArray("tree");
            doc.files().forEach((path,content)->{if(!StageDocument.blob(content).equals(old.get(path)))entries.addObject().put("path",path)
                .put("mode","100644").put("type","blob").put("content",content);});
            var commit=mapper.createObjectNode().put("message","Approved "+doc.type()+" · "+doc.digest()+"\n\nOpenSpec "+run+" "+signature)
                .put("tree",GitHubRepository.hash(requests.post("/git/trees",change)));
            commit.putArray("parents").add(parent);
            String next=GitHubRepository.hash(requests.post("/git/commits",commit));
            if(head==null)requests.post("/git/refs",mapper.createObjectNode().put("ref","refs/heads/"+branch).put("sha",next));
            else requests.request("PATCH","/git/refs/heads/"+branch,mapper.createObjectNode().put("sha",next).put("force",false),false);
            if(!next.equals(repository.ref(branch,false))||!signature.equals(StageDocument.signature(StageDocument.existing(treeReader.apply(next)))))throw ApiError.unavailable("bpmn-git-ref-readback");
            head=next;
        }
        return Map.of("branch",branch,"commitSha",head,"sha256",doc.digest(),
            "url","https://github.com/"+config.repository()+"/blob/"+head+"/"+doc.path());
    }
    /** Materialize the approved OpenSpec change before code generation; exact readback is mandatory. */
    public Checkout prepareOpenSpec(UUID run,UUID operation,String requestedBase,Map<String,String> files,boolean reconcile){
        repository.verifyRepository();checkBase.run();
        if(!config.baseSha().equals(requestedBase)||!requestedBase.equals(repository.ref(config.baseBranch(),false)))throw ApiError.invalid("bpmn-git-base-changed");
        String branch=repository.branch(run),head=repository.ref(branch,true);
        if(head==null){
            if(reconcile)throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
            head=checkoutBranch.apply(run,requestedBase).headSha();
        }
        String message="SDD OpenSpec "+run+" / "+operation;
        if(requestedBase.equals(head)){
            if(reconcile)throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
            var treeRequest=mapper.createObjectNode().put("base_tree",GitHubRepository.hash(treeReader.apply(head)));
            var entries=treeRequest.putArray("tree");
            files.forEach((name,content)->entries.addObject().put("path",name).put("mode","100644").put("type","blob").put("content",content));
            var body=mapper.createObjectNode().put("message",message).put("tree",GitHubRepository.hash(requests.post("/git/trees",treeRequest)));
            body.putArray("parents").add(requestedBase);
            String next=GitHubRepository.hash(requests.post("/git/commits",body));
            requests.request("PATCH","/git/refs/heads/"+branch,mapper.createObjectNode().put("sha",next).put("force",false),false);
            head=next;
        }
        JsonNode commit=requests.get("/git/commits/"+head);
        if(!head.equals(repository.ref(branch,false))||!head.equals(commit.path("sha").asText())||
            !message.equals(commit.path("message").asText())||commit.path("parents").size()!=1||
            !requestedBase.equals(commit.path("parents").path(0).path("sha").asText()))throw ApiError.unavailable("bpmn-openspec-commit-unconfirmed");
        verifyOpenSpec(head,files);
        // Everything outside the new OpenSpec directory must remain byte-identical to the base.
        Map<String,String> before=new TreeMap<>(),after=new TreeMap<>();
        for(JsonNode entry:treeReader.apply(requestedBase).path("tree")){
            if(!"tree".equals(entry.path("type").asText()))before.put(entry.path("path").asText(),entry.path("mode").asText()+":"+GitHubRepository.hash(entry));
        }
        for(JsonNode entry:treeReader.apply(head).path("tree")){
            String path=entry.path("path").asText();
            if(!path.startsWith("openspec/")&&!"tree".equals(entry.path("type").asText()))after.put(path,entry.path("mode").asText()+":"+GitHubRepository.hash(entry));
        }
        if(!before.equals(after))throw ApiError.invalid("bpmn-openspec-unexpected-source");
        return new Checkout(config.repository(),branch,head);
    }
    public void verifyOpenSpec(String commit,Map<String,String> expected){
        Set<String> seen=new HashSet<>();
        for(JsonNode entry:treeReader.apply(commit).path("tree")){
            String path=entry.path("path").asText();
            if(!path.startsWith("openspec/")||"tree".equals(entry.path("type").asText()))continue;
            if(!expected.containsKey(path)||!seen.add(path)||!"blob".equals(entry.path("type").asText())||!"100644".equals(entry.path("mode").asText()))
                throw ApiError.invalid("bpmn-openspec-unexpected-file");
            String id=GitHubRepository.hash(entry);JsonNode blob=requests.get("/git/blobs/"+id);
            if(!id.equals(blob.path("sha").asText())||!"base64".equals(blob.path("encoding").asText()))throw ApiError.unavailable("bpmn-openspec-blob");
            byte[] data;
            try{data=Base64.getMimeDecoder().decode(blob.path("content").asText());}catch(IllegalArgumentException ex){throw ApiError.unavailable("bpmn-openspec-blob");}
            if(data.length>BpmnOpenSpec.MAX_PROJECTION_FILE_BYTES||data.length!=blob.path("size").asInt(-1)||!Arrays.equals(data,expected.get(path).getBytes(StandardCharsets.UTF_8)))
                throw ApiError.unavailable("bpmn-openspec-content-mismatch");
        }
        if(!seen.equals(expected.keySet()))throw ApiError.unavailable("bpmn-openspec-content-mismatch");
    }
}
