package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.orchestrator.*;
import org.sdd.orchestrator.bpmn.BpmnProductService.*;
import static org.sdd.orchestrator.bpmn.BpmnProductService.PROFILE;

/** Compatibility of immutable, previously admitted product profiles. */
final class ProductAdmission {
    private ProductAdmission() {}
    // A verified, explicit Windows cutover may replace only the pre-browser policy and image.
    // Reconstruct the original fingerprint. Any other change (models, team, repo, roles, etc.) fails closed.
    static String legacyBrowserProfile(ObjectMapper canonical,com.fasterxml.jackson.databind.node.ObjectNode current,String image)
            throws java.io.IOException{
        if(!image.matches("sha256:[a-f0-9]{64}")||image.equals(current.path("sandboxImageId").asText()))
            throw new IllegalArgumentException("Invalid browser upgrade");
        var old=current.deepCopy().put("sandboxImageId",image)
            .put("admissionPolicySha256","81a2b81bfc3f50a64c3c39fb3df2b7a18c9ed8208c6091c2df8d635e5fb18c77");
        return PROFILE+":"+Workflow.hash(canonical.writeValueAsString(old));
    }
    private static com.fasterxml.jackson.databind.node.ObjectNode withLegacyRoles(
            com.fasterxml.jackson.databind.node.ObjectNode current,com.fasterxml.jackson.databind.JsonNode hashes){
        var old=current.deepCopy();
        old.remove("frontendContractSha256");
        old.put("teamContractSha256",hashes.required("team").asText());
        for(var row:old.required("roleContracts")){
            ((com.fasterxml.jackson.databind.node.ObjectNode)row).put("contractSha256",hashes.required(row.required("role").asText()).asText());
        }
        return old;
    }
    private static final String BROWSER_POLICY="2876975ac578a7402774a71d7b9f6bd32f8eeab39b102691b9d5007fb1b94f9e";
    private static final String QUIET_SPECTRAL_POLICY="d10fe5dcd03c42da2691de723f34b16b9ecd438d7e625e1205388c2c0321c5a1";
    static final String SNAPSHOT_POLICY="e3ee33656359390ed661b561f6bef0f7c1c91985f17db56a3f08b8e8df8acb18";
    // Only the adapter changed. Preserve exact model, gateway, protocol and checkout line endings.
    static Set<String> snapshotPredecessors(String current,String model)throws java.io.IOException{
        if(!model.matches("[A-Za-z0-9._-]{0,100}"))throw new IllegalArgumentException("Invalid model");
        try(var stream=BpmnProductService.class.getResourceAsStream("/practice/snapshot-transport.json")){
            var approved=new ObjectMapper().readTree(Objects.requireNonNull(stream));
            for(int i=0;i<approved.required("adapter").size();i++)
                for(var gateway:approved.required("gateway"))for(var protocol:approved.required("protocol")){
                    String tail="|"+gateway.asText()+"|"+protocol.asText()+"|codex-cli-0.170.0-pilot1|"+model;
                    String session=Workflow.hash(approved.required("beforeRecallAdapter").get(i).asText()+tail);
                    String bounded=Workflow.hash(approved.required("beforeSessionAdapter").get(i).asText()+tail);
                    String diagnostics=Workflow.hash(approved.required("beforeBoundedAdapter").get(i).asText()+tail);
                    String artifact=Workflow.hash(approved.required("beforeDiagnosticsAdapter").get(i).asText()+tail);
                    String recovery=Workflow.hash(approved.required("beforeArtifactAdapter").get(i).asText()+tail);
                    String before=Workflow.hash(approved.required("beforeRecoveryAdapter").get(i).asText()+tail);
                    String timed=Workflow.hash(approved.required("timingAdapter").get(i).asText()+tail);
                    String earlier=Workflow.hash(approved.required("previousAdapter").get(i).asText()+tail);
                    if(current.equals(Workflow.hash(approved.required("adapter").get(i).asText()+tail)))
                        return Set.of(session,bounded,diagnostics,artifact,recovery,before,timed,earlier);
                    if(current.equals(session))return Set.of(bounded,diagnostics,artifact,recovery,before,timed,earlier);
                    if(current.equals(bounded))return Set.of(diagnostics,artifact,recovery,before,timed,earlier);
                    if(current.equals(diagnostics))return Set.of(artifact,recovery,before,timed,earlier);
                    if(current.equals(artifact))return Set.of(recovery,before,timed,earlier);
                    if(current.equals(recovery))return Set.of(before,timed,earlier);
                    if(current.equals(before))return Set.of(timed,earlier);
                    if(current.equals(timed))return Set.of(earlier);
                }
        }
        return Set.of();
    }
    // The object policy was deployed with two adapters. Their bytes may differ by checkout EOL.
    static Set<String> previousTransports(String current,String model)throws java.io.IOException{
        if(!model.matches("[A-Za-z0-9._-]{0,100}"))throw new IllegalArgumentException("Invalid model");
        JsonNode approved;
        try(var stream=BpmnProductService.class.getResourceAsStream("/practice/snapshot-transport.json")){
            approved=new ObjectMapper().readTree(Objects.requireNonNull(stream));
        }
        String suffix="|codex-cli-0.170.0-pilot1|"+model;
        var prior=new HashSet<String>();
        boolean verified=false;
        for(String kind:List.of("adapter","beforeRecallAdapter","beforeSessionAdapter","beforeBoundedAdapter","beforeDiagnosticsAdapter","beforeArtifactAdapter","beforeRecoveryAdapter","timingAdapter","previousAdapter","mcpAdapter"))
            for(var adapter:approved.required(kind))
                for(var gateway:approved.required("gateway")){
                    String prefix=adapter.asText()+"|"+gateway.asText()+"|";
                    if(!kind.equals("mcpAdapter"))for(var protocol:approved.required("protocol"))
                        verified|=Workflow.hash(prefix+protocol.asText()+suffix).equals(current);
                    if(kind.equals("previousAdapter")||kind.equals("mcpAdapter"))for(var protocol:approved.required("previousProtocol"))
                        prior.add(Workflow.hash(prefix+protocol.asText()+suffix));
                }
        if(!verified)throw new IllegalArgumentException("Unknown snapshot transport");
        return Set.copyOf(prior);
    }
    static final String OBJECT_POLICY="242473931f03c82282e7e085f2008729d461b8cb2bf3ca31c8ef3f51f66c521b";
    // Only the structural capacity was relaxed. Proof for an already accepted predecessor
    // remains valid in this direction. New checks still require the installed policy exactly.
    static boolean acceptsPredecessor(String active,String recorded){
        return active.equals(recorded)||SNAPSHOT_POLICY.equals(active)&&Set.of(OBJECT_POLICY,QUIET_SPECTRAL_POLICY).contains(recorded)||OBJECT_POLICY.equals(active)&&QUIET_SPECTRAL_POLICY.equals(recorded);
    }
    /** Historical fingerprints only. No archived instruction is loaded into the model. */
    static Set<String> admittedProfiles(ObjectMapper canonical,com.fasterxml.jackson.databind.node.ObjectNode current,String image)
            throws java.io.IOException{
        var profiles=new TreeSet<String>();
        // A focused pilot may have been published before peer retirement. Change just
        // the controls digest, without recursively combining it with archived roles,
        // predecessor validators or pre-browser sandbox images.
        String policy=current.path("admissionPolicySha256").asText();
        if((SNAPSHOT_POLICY.equals(policy)||OBJECT_POLICY.equals(policy))&&
            BpmnArtifactPolicy.current().digest().equals(current.path("artifactControlsSha256").asText())){
            for(String old:List.of("e423fef784429f55edf4ede4298c0ecd891976617fb877bec1c490782a6cc4fd",
                                   "8945091232a6bb53f15febcafd705eab0718262f26086a7482c4681ee4da9436")){
                var prior=current.deepCopy().put("artifactControlsSha256",old);
                profiles.add(PROFILE+":"+Workflow.hash(canonical.writeValueAsString(prior)));
            }
        }
        profiles.add(PROFILE+":"+Workflow.hash(canonical.writeValueAsString(current)));
        if(image!=null)profiles.add(legacyBrowserProfile(canonical,current,image));
        try(var stream=BpmnProductService.class.getResourceAsStream("/practice/legacy-role-hashes.json")){
            var archive=canonical.readTree(Objects.requireNonNull(stream));
            for(String platform:List.of("lf","crlf")){
                var hashes=archive.required(platform);
                var old=withLegacyRoles(current,hashes);
                profiles.add(PROFILE+":"+Workflow.hash(canonical.writeValueAsString(old)));
                if(image!=null)profiles.add(legacyBrowserProfile(canonical,old,image));
            }
        }
        if(OBJECT_POLICY.equals(current.path("admissionPolicySha256").asText()))
            profiles.addAll(admittedProfiles(canonical,current.deepCopy().put("admissionPolicySha256",QUIET_SPECTRAL_POLICY),image));
        // Only the Spectral stdout fix. Preserve every other pin, including the Java image.
        if(QUIET_SPECTRAL_POLICY.equals(current.path("admissionPolicySha256").asText()))
            profiles.addAll(admittedProfiles(canonical,current.deepCopy().put("admissionPolicySha256",BROWSER_POLICY),null));
        return Set.copyOf(profiles);
    }
    // Exact 0.170.0 adapter update. Each pair preserves gateway, protocol, model and checkout line endings.
    private static final Map<String,String> PRE_MCP=Map.of(
        "c8a49c6cc736996e3724e759cbe66d52c00f4f1f9ad42a9285da188e4938be90","ec36c878b60d00f77d7d20d9b3649a35e4eb76265aa95d0295eb8dc65f314ec0",
        "f1fb17b8e3ad05be52a6b48e48b9edede45da53080d7104edde9f4d14633db1c","9dd51c23eab5d6c1685c0d860d627a9b6f9606bdabd425950a95dbe05853bcef",
        "306d23de234c0619e4b6c4ac4624cac9b77673053bd22ffaa59bed01b31f1c5d","88d9cd5c2e1d0fc1dc369738459ddcc1fad63635a1e9d1b150e4303179c195cb",
        "2b6f80619a08d5289296a4fcd318fa5940d1a4104bb4c3ec29c9e93f5399fcb9","20d29d83e1b6bc8a2a99751ca0b8176ea2aaf994f6722fee2f2b2326b34cd31f",
        "5bc50f8ea9d31f718b8551c09e7b99b01074933ccb6f9d34ac61a66c3a179c75","a03baa4cd273c43c0b9afe08cf3a1b8d23ea6dd7542b69d11de73baff3b79d33",
        "659ec499b06f4f93147a1e5ee53c4ee3cb886e15e39b2fcb8f03e2fc1c73647f","a0960f9f2da0da5295a31e4de7948d13dfad4476355dd836c0c9c69c820259f9",
        "2c41453b82e4c0814fc67d5952c1301297e6fd3b65f2387f877031a1e01aa2e8","1cd8aaf304382c296ce24d4cfc9c8072b64d9da14e99dbc3c305d73cdab36ceb",
        "2c1fe1237f82255a2ed943913f9bc2e22d290a413b290b88ece3ca1a517b1b25","2b98e07a90ab0ac94daca6489973a3f072dba9bccc1f26cf61a3f98130cfb68c");
    static Map<String,ModelPin> memoryTransitions(ObjectMapper mapper,com.fasterxml.jackson.databind.node.ObjectNode current,
                                                           String image)throws java.io.IOException{
        var pins=current.path("modelPins");
        if(!pins.isObject()||pins.isEmpty())return Map.of();
        var pin=mapper.treeToValue(pins.elements().next(),ModelPin.class);
        if(!"reasoning".equals(pin.profile())||!"codex-cli-0.170.0-pilot1".equals(pin.revision()))return Map.of();
        String previous=PRE_MCP.get(pin.sha256());
        if(previous==null)return Map.of();
        var prior=current.deepCopy();
        for(var item:prior.path("modelPins")){
            if(!mapper.valueToTree(pin).equals(item))return Map.of();
            ((com.fasterxml.jackson.databind.node.ObjectNode)item).put("sha256",previous);
        }
        var allowed=new HashMap<>(browserPinTransitions(mapper,prior,image));
        var oldPin=new ModelPin(pin.profile(),pin.revision(),previous);
        for(String profile:admittedProfiles(mapper,prior,image))allowed.put(profile,oldPin);
        return allowed;
    }
    // start-gateway.ps1 fingerprints adapter.py, gateway.yml, protocol.py, CLI revision and model.
    // The browser rollout changed protocol.py alone. Admit only the reviewed default Codex pairs.
    static Map<String,ModelPin> browserPinTransitions(ObjectMapper canonical,
            com.fasterxml.jackson.databind.node.ObjectNode current,String image) throws java.io.IOException{
        if(image==null||!Set.of(BROWSER_POLICY,QUIET_SPECTRAL_POLICY,OBJECT_POLICY).contains(current.path("admissionPolicySha256").asText()))return Map.of();
        var pins=current.path("modelPins");
        if(!pins.isObject()||pins.isEmpty())return Map.of();
        var pin=canonical.treeToValue(pins.elements().next(),ModelPin.class);
        if(!"reasoning".equals(pin.profile())||!"codex-cli-0.170.0-pilot1".equals(pin.revision()))return Map.of();
        for(var item:pins)if(!canonical.valueToTree(pin).equals(item))return Map.of();
        String previous=switch(pin.sha256()){
            // Windows checkout with CRLF protocol, or with LF pinned by .gitattributes.
            case "2b98e07a90ab0ac94daca6489973a3f072dba9bccc1f26cf61a3f98130cfb68c",
                 "1cd8aaf304382c296ce24d4cfc9c8072b64d9da14e99dbc3c305d73cdab36ceb" ->
                 "e845ad268246607b97024dfa89acab40104589a8e46a8d65eaadd6071d58f4cf";
            case "ec36c878b60d00f77d7d20d9b3649a35e4eb76265aa95d0295eb8dc65f314ec0" ->
                 "4921dd07b648aa482da636f4587c4f644bfa1d00c12b654f8cdecedf21292412";
            default -> null;
        };
        if(previous==null)return Map.of();
        var old=current.deepCopy();
        for(var row:old.required("modelPins")){
            ((com.fasterxml.jackson.databind.node.ObjectNode)row).put("sha256",previous);
        }
        // Only a pre-browser policy + old sandbox + archived roles can carry the old pin.
        var prior=new ModelPin(pin.profile(),pin.revision(),previous);
        var result=new HashMap<String,ModelPin>();
        try(var stream=BpmnProductService.class.getResourceAsStream("/practice/legacy-role-hashes.json")){
            var archive=canonical.readTree(Objects.requireNonNull(stream));
            for(String platform:List.of("lf","crlf")){
                result.put(legacyBrowserProfile(canonical,withLegacyRoles(old,archive.required(platform)),image),prior);
            }
        }
        return Map.copyOf(result);
    }
}
