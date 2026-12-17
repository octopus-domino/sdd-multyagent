package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

/** Narrow only structurally independent, file-free members on a verified partial review. */
final class ReviewInputs {
    private ReviewInputs(){}
    private static final Set<String> LOCAL=Set.of("TASK","SCENARIO","CONTRACT_TEST","AUTOTEST","CRITERION");
    static int slice(ObjectNode packet){
        var impact=packet.at("/executionEvidence/impact");
        var retained=packet.path("retainedObjects");
        if(!"OBJECT_DELTA".equals(impact.path("reason").asText())||!retained.isObject()||retained.isEmpty()||
            impact.path("retained").asInt()!=retained.size()||impact.path("useFullIndex").asBoolean()||
            !impact.path("documentFields").isEmpty()||impact.path("changes").isEmpty()||
            !packet.at("/executionEvidence/stageHandoffs").isEmpty()||packet.has("question"))return 0;
        var active=new HashSet<String>();
        var hidden=new HashSet<String>();
        var ids=new HashSet<String>();
        var refs=new HashMap<String,JsonNode>();
        var queue=new ArrayDeque<String>();
        for(var node:packet.at("/artifact/nodes")){
            String id=node.path("id").asText();
            if(id.isBlank()||!ids.add(id)||!node.path("links").isArray())return 0;
            if(retained.has(id))hidden.add(id);
            else {active.add(id);queue.add(id);}
            refs.put(id,node);
        }
        if(hidden.size()!=retained.size()||active.size()!=impact.path("review").asInt()||active.isEmpty())return 0;
        for(var row:impact.path("changes"))if(!active.contains(row.path("id").asText()))return 0;
        for(var target:packet.path("verifyTargets"))if(!active.contains(target.path("target").asText()))return 0;
        String mentioned=packet.path("conversation").toString()+packet.path("executionEvidence").toString();
        for(var doc:packet.path("acceptedDependencies")){
            if(!doc.path("nodes").isArray()||doc.has("mcpFiles")||doc.has("objectIds"))return 0;
            for(var node:doc.path("nodes")){
                String id=node.path("id").asText();
                if(id.isBlank()||!ids.add(id)||!node.path("links").isArray())return 0;
                refs.put(id,node);
                if(!LOCAL.contains(node.path("kind").asText())||node.hasNonNull("file")||
                    !doc.path("files").isEmpty()||mentioned.contains(id))queue.add(id);
            }
        }
        var keep=new HashSet<String>();
        while(!queue.isEmpty()){
            String id=queue.remove();
            if(!keep.add(id))continue;
            if(!refs.containsKey(id)||hidden.contains(id))return 0;
            for(var link:refs.get(id).path("links"))queue.add(link.asText());
        }
        // Only omit inputs reachable from retained rows. Unclassified and shared inputs stay.
        var old=new HashSet<String>();
        queue.addAll(hidden);
        while(!queue.isEmpty()){
            String id=queue.remove();
            if(!old.add(id))continue;
            if(!refs.containsKey(id))return 0;
            for(var link:refs.get(id).path("links"))queue.add(link.asText());
        }
        old.removeAll(keep);old.removeAll(hidden);
        if(old.isEmpty())return 0;
        // A remaining row must never refer to an omitted input.
        for(var e:refs.entrySet())if(!old.contains(e.getKey())&&!hidden.contains(e.getKey()))
            for(var ref:e.getValue().path("links"))if(old.contains(ref.asText()))return 0;
        for(var dep:packet.path("acceptedDependencies"))
            ((ObjectNode)dep).withArray("nodes").removeIf(n->old.contains(n.path("id").asText()));
        var list=packet.putArray("inputsOfRetainedOnly");
        old.stream().sorted().forEach(list::add);
        return old.size();
    }

    /** Compare measured, confirmed calls within one profile, policy, task kind and size band. */
    static boolean preferTools(List<RunPassport.Usage> history,String stage,String role,long bytes,boolean delta){
        if(history==null||history.isEmpty())return false;
        String direct=delta?"DELTA":"DIRECT",tools=delta?"DELTA_MCP":"MCP";
        var recent=history.getLast();
        var inline=new ArrayList<Long>();var remote=new ArrayList<Long>();
        for(var u:history){
            if(!stage.equals(u.stage())||!role.equals(u.role())||!"collective.review".equals(u.operation())||
               u.input()==null||u.output()==null||u.unconfirmed()!=0||u.model()==null||u.epoch()==null||
               !u.model().equals(recent.model())||!u.epoch().equals(recent.epoch())||
               u.requestBytes()<bytes/2||u.requestBytes()>bytes*2)continue;
            if(direct.equals(u.strategy()))inline.add(u.input()+u.output());
            if(tools.equals(u.strategy()))remote.add(u.input()+u.output());
        }
        if(inline.size()<2||remote.size()<2)return false;
        Collections.sort(inline);Collections.sort(remote);
        return remote.get(remote.size()/2)<inline.get((inline.size()-1)/2)*0.8;
    }
}
