package org.sdd.orchestrator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Чистая модель отпечатков: неизменившиеся редакции могут сохранять решения только при тех же зависимостях. */
public final class ApprovalGraph {
    /** Один самостоятельный артефакт: документ или API/пакет исходных файлов. */
    public record Unit(String key,String type,String stepId,int attempt,String contentSha256,String routeSha256,List<String> dependencies) {}
    /** Отпечаток редакции вместе с транзитивными зависимостями и закреплённой политикой. */
    public record Revision(Unit unit,String revisionSha256) {}
    /** Проверяет граф и вычисляет отпечатки независимо от порядка входных элементов. */
    public static List<Revision> revisions(List<Unit> units,String contextKey) {
        return revisions(units,contextKey,Map.of());
    }

    /** Per-artifact context bindings let the story remain approved when its first knowledge package is created. */
    public static List<Revision> revisions(List<Unit> units,String contextKey,Map<String,String> contexts) {
        Map<String,Unit> byKey=new LinkedHashMap<>();
        for(Unit u:units) {
            if(byKey.putIfAbsent(u.key(),u)!=null||u.contentSha256()==null||!u.contentSha256().matches("[a-f0-9]{64}")||u.routeSha256()==null||!u.routeSha256().matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("invalid-unit");
        }
        Map<String,String> resolved=new HashMap<>();
        List<Revision> out=new ArrayList<>();
        for(Unit u:units) out.add(new Revision(u,fingerprint(u.key(),byKey,resolved,new TreeSet<>(),contextKey,contexts)));
        return List.copyOf(out);
    }
    /** DFS с проверкой отсутствующих связей и циклов. */
    private static String fingerprint(String key,Map<String,Unit> units,Map<String,String> resolved,TreeSet<String> visiting,String contextKey,Map<String,String> contexts) {
        if(resolved.containsKey(key))return resolved.get(key);
        Unit u=units.get(key);
        if(u==null||!visiting.add(key))throw new IllegalArgumentException("invalid-approval-dependency");
        StringBuilder text=new StringBuilder(contextKey).append('|').append(u.key()).append('|').append(u.type()).append('|').append(u.contentSha256()).append('|').append(u.routeSha256());
        if(contexts.containsKey(key))text.append("|knowledge:").append(contexts.get(key));
        for(String dep:new TreeSet<>(u.dependencies()))text.append('|').append(dep).append(':').append(fingerprint(dep,units,resolved,visiting,contextKey,contexts));
        visiting.remove(key);
        String result=Workflow.hash(text.toString());
        resolved.put(key,result);return result;
    }
    /** Возвращает именно изменившиеся и транзитивно затронутые элементы. */
    public static List<String> affected(List<Revision> old,List<Revision> next) {
        Map<String,String> before=new HashMap<>(),after=new HashMap<>();
        old.forEach(r->before.put(r.unit().key(),r.revisionSha256()));
        next.forEach(r->after.put(r.unit().key(),r.revisionSha256()));
        TreeSet<String> keys=new TreeSet<>(before.keySet());keys.addAll(after.keySet());
        return keys.stream().filter(k->!java.util.Objects.equals(before.get(k),after.get(k))).toList();
    }
    private ApprovalGraph() {}
}
