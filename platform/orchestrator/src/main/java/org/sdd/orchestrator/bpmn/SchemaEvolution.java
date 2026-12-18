package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.common.Input;
import org.sdd.common.ApiError;

/** Compare two immutable approved views. DDL is exported only, never executed by the server. */
final class SchemaEvolution {
    private SchemaEvolution(){}
    private static DomainCompiler data(ProductGraphStore.Frame frame){
        var compiler=new DomainCompiler();
        for(var n:frame.nodes())if(n.source().equals("Model")&&n.kind().equals("DATA")){
            if(frame.stale().containsKey(n.key()))return null;
            compiler.add(new ObjectLedger.Entry("product",n.version(),n.key(),n.kind(),"Data\n"+n.body(),n.sha(),List.of()));
        }
        if(compiler.invalid||!compiler.warnings.isEmpty())return null;
        for(var table:compiler.tables.values())
            if(table.values().stream().filter(n->n.path("key").asBoolean()).count()>1)return null;
        return compiler;
    }
    static DomainCompiler.Bundle generate(ProductGraphStore.Frame prior,ProductGraphStore.Frame next,String head){
        if(!prior.project().equals(next.project())||prior.version()>=next.version()||
            !prior.history().subList(0,prior.version()).equals(next.history().subList(0,prior.version())))
            throw RunStore.conflict();
        var bundle=DomainCompiler.from(next,head);
        var before=data(prior);var after=data(next);
        var messages=new ArrayList<>(bundle.warnings());
        var sql=new StringBuilder();
        var blockers=new ArrayList<String>();
        if(before==null||after==null)blockers.add("Есть устаревшие или неполные описания данных");
        else{
            for(var name:before.tables.keySet()){
                var old=before.tables.get(name);var current=after.tables.get(name);
                if(current==null){blockers.add(name+" · удаление или переименование таблицы");continue;}
                for(var field:old.keySet())if(!old.get(field).equals(current.get(field)))
                    blockers.add(name+"."+field+" · удаление или изменение определения");
            }
            for(var table:after.tables.entrySet()){
                String name=table.getKey();
                if(!before.tables.containsKey(name)){
                    String ddl=bundle.files().get(name+".sql");
                    if(ddl==null)blockers.add(name+" · нет проверенного DDL");
                    else sql.append(ddl);
                    continue;
                }
                for(var column:table.getValue().entrySet())if(!before.tables.get(name).containsKey(column.getKey())){
                    var fact=column.getValue();
                    if(fact.path("required").asBoolean()||fact.path("key").asBoolean())
                        blockers.add(name+"."+column.getKey()+" · нужен план заполнения существующих строк");
                    else sql.append("ALTER TABLE ").append(DomainCompiler.quote(name)).append(" ADD COLUMN ")
                        .append(DomainCompiler.quote(column.getKey())).append(" ")
                        .append(DomainCompiler.SQL.get(fact.path("type").asText())).append(";\n");
                }
            }
        }
        var files=new TreeMap<>(bundle.files());var hashes=new TreeMap<>(bundle.hashes());
        if(!blockers.isEmpty()){
            messages.add("Миграция целиком заблокирована. Нужен разбор изменений схемы.");
            messages.addAll(blockers.stream().limit(32).toList());
        }else if(sql.isEmpty())messages.add("Схема данных не изменилась");
        else{
            String file="V"+next.version()+"__from_"+prior.version()+".sql";
            String body="-- PostgreSQL · "+prior.head()+" -> "+next.head()+"\n"+sql;
            if(files.values().stream().mapToLong(Input::utf8Bytes).sum()+Input.utf8Bytes(body)>2_000_000)
                throw ApiError.invalid("model-migration-size");
            files.put(file,body);hashes.put(file,Workflow.hash(body));
        }
        return new DomainCompiler.Bundle(head,files,hashes,messages,bundle.sources());
    }
}
