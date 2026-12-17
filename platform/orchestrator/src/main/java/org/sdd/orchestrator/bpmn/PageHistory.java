package org.sdd.orchestrator.bpmn;

import java.util.*;

/** Page metadata is numeric and scoped. No object names, raw content or credentials leave the store. */
final class PageHistory {
    private PageHistory(){}
    static String kind(String stage,String id,int offset,boolean mandatory){
        if(mandatory)return "REQUIRED";
        if(offset>0)return "CONTINUATION";
        if(id.startsWith("FILE:"))return "FILE";
        return switch(stage){
            case "passports","skills","knowledge","decisions"->"RULES";
            case "assignment"->"INPUT";
            case "draft"->"DRAFT";
            default->"OBJECT";
        };
    }
    static String encode(Set<String> hashes,Map<String,String> attrs){
        var rows=new StringJoiner(",");
        for(var hash:hashes)rows.add(hash+attrs.getOrDefault(hash,""));
        return rows.length()<=16640?rows.toString():String.join(",",hashes);
    }
    static RunPassport.Trace decode(Set<String> seen,String pages,RunPassport.Trace base){
        int repeated=0,bytes=0,unknown=0;
        var types=new TreeMap<String,Integer>();
        if(pages!=null&&!pages.isBlank())for(String row:pages.split(",")){
            String[] parts=row.split(":",3);
            if(seen.add(parts[0]))continue;
            repeated++;
            if(parts.length==3&&parts[1].matches("[0-9]{1,5}")&&
                Set.of("REQUIRED","CONTINUATION","FILE","RULES","INPUT","DRAFT","OBJECT").contains(parts[2])){
                bytes+=Integer.parseInt(parts[1]);
                types.merge(parts[2],1,Integer::sum);
            }else unknown++;
        }
        return new RunPassport.Trace(base.calls(),base.bytes(),base.batches(),base.reads(),base.repeats(),
            base.omittedBytes(),base.writes(),repeated,bytes,unknown,Map.copyOf(types));
    }
}
