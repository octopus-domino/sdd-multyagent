package org.sdd.common;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** Local, text-only transport header removed by the pilot adapter before prompt construction. */
public record CodexTiming(int hard,int idle){
    public CodexTiming{
        if(hard<120||hard>900||idle<120||idle>hard)throw new IllegalArgumentException("Invalid Codex time limits");
    }
    public int gateway(){return hard+30;}
    public int caller(){return gateway()+20;}
    public void attach(ObjectNode body,String sha){
        var system=(ObjectNode)body.at("/messages/0");
        if(!"system".equals(system.path("role").asText())||!sha.matches("[a-f0-9]{64}"))throw ApiError.invalid("invalid-time-policy");
        system.put("content","SDD-TIME/1 "+hard+" "+idle+" "+sha+"\n"+system.path("content").asText());
    }
    public static int gatewayTimeout(ObjectNode body,String sha,int fallback){
        String text=body.at("/messages/0/content").asText();
        if(!text.startsWith("SDD-TIME/1 "))return fallback;
        var line=text.split("\n",2)[0].split(" ",-1);
        if(line.length!=4||!line[3].equals(sha)||!"system".equals(body.at("/messages/0/role").asText()))
            throw ApiError.invalid("model-version-changed");
        try{return new CodexTiming(Integer.parseInt(line[1]),Integer.parseInt(line[2])).gateway();}
        catch(IllegalArgumentException ex){throw ApiError.invalid("invalid-time-policy");}
    }
}
