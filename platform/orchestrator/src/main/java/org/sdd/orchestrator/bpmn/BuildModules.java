package org.sdd.orchestrator.bpmn;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;

/** Additional checks. No module result substitutes for the full commit test. */
final class BuildModules {
    record Module(String name,String source,List<String> needs){
        boolean external(){return source.contains(":");}
    }
    record Unit(String commit,Map<String,String> files){
        Unit{files=Map.copyOf(files);}
    }
    record Proof(String name,String digest,String receiptId,String status){}
    private static ApiError invalid(){return ApiError.invalid("bpmn-module-graph");}

    static List<Module> parse(String value){
        if(value==null||value.isBlank())return List.of();
        if(value.length()>4096)throw invalid();
        var pending=new TreeMap<String,Module>();
        for(String line:value.strip().split("\\R")){
            String[] fields=line.strip().split("\\s+");
            if(fields.length<2||!fields[0].matches("[A-Za-z][A-Za-z0-9_-]{0,39}"))throw invalid();
            String source=fields[1];
            if(source.contains(":")){
                String[] parts=source.split(":",-1);
                if(parts.length!=3||!parts[0].matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")||
                        !parts[1].matches("[1-9][0-9]{0,7}")||!BpmnGitHubExecutor.sha(parts[2]))throw invalid();
            }else if(!source.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*"))throw invalid();
            for(var existing:pending.values()){
                String other=existing.source();
                if(source.equals(other)||source.startsWith(other+".")||other.startsWith(source+"."))throw invalid();
            }
            var needs=List.of(fields).subList(2,fields.length);
            if(new HashSet<>(needs).size()!=needs.size()||pending.put(fields[0],new Module(fields[0],source,needs))!=null||pending.size()>32)
                throw invalid();
        }
        var sorted=new ArrayList<Module>();
        while(!pending.isEmpty()){
            int before=pending.size();
            for(var m:List.copyOf(pending.values())){
                if(!sorted.stream().map(Module::name).toList().containsAll(m.needs()))continue;
                sorted.add(m);
                pending.remove(m.name());
            }
            if(before==pending.size())throw invalid();
        }
        return List.copyOf(sorted);
    }

    static Unit local(Module module,Unit root,Map<String,Unit> prior,Set<String> external){
        String folder=module.source().replace('.','/')+"/";
        var files=new TreeMap<String,String>();
        files.put("pom.xml",root.files().get("pom.xml"));
        root.files().forEach((path,body)->{
            if(path.startsWith("src/main/java/"+folder)||path.startsWith("src/test/java/"+folder))files.put(path,body);
        });
        BpmnGitHubExecutor.validateBuild(files);
        // Local dependencies compile from their transitive production sources. Separate
        // services impose an ordering/invalidation edge only, never a classpath injection.
        for(String name:module.needs())if(!external.contains(name))
            prior.get(name).files().forEach((path,body)->{
                if(path.startsWith("src/main/java/")&&files.putIfAbsent(path,body)!=null&&!body.equals(files.get(path)))throw invalid();
            });
        return new Unit(root.commit(),files);
    }
    static String fingerprint(Module m,Unit unit,String environment,Map<String,String> prior){
        StringBuilder text=new StringBuilder("module-v1|").append(environment).append('|').append(m.name()).append('|').append(m.source());
        for(String name:m.needs())text.append('|').append(name).append('=').append(Objects.requireNonNull(prior.get(name)));
        new TreeMap<>(unit.files()).forEach((path,body)->text.append('|').append(path).append('=').append(Workflow.hash(body)));
        return Workflow.hash(text.toString());
    }
    interface Check {Proof verify(Module module,Unit unit,String digest);}
    static List<Proof> run(List<Module> modules,Unit root,String environment,Function<Module,Unit> fetch,Check check){
        if(modules.isEmpty())return List.of();
        var units=new HashMap<String,Unit>();
        var keys=new TreeMap<String,String>();
        var proofs=new ArrayList<Proof>();
        var pinned=new HashMap<String,Future<Unit>>();
        try(var pool=Executors.newFixedThreadPool(3)){
            for(var module:modules)if(module.external())pinned.put(module.name(),pool.submit(()->fetch.apply(module)));
            for(var m:modules){
                Unit unit=m.external()?pinned.get(m.name()).get():local(m,root,units,pinned.keySet());
                units.put(m.name(),unit);
                String digest=fingerprint(m,unit,environment,keys);
                keys.put(m.name(),digest);
                var proof=check.verify(m,unit,digest);
                proofs.add(proof);
                if(!"PASS".equals(proof.status()))break;
            }
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();throw ApiError.unavailable("bpmn-module-interrupted");
        }catch(ExecutionException e){
            if(e.getCause() instanceof ApiError err)throw err;
            throw ApiError.unavailable("bpmn-module-read");
        }
        return List.copyOf(proofs);
    }
}
