package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;

class BuildModulesTest {
    @Test void onlyIndependentRunsShareAPoll(){
        var run=UUID.randomUUID();
        var a=new BpmnProcessRuntime.Ready(run,"a","hash","org/a","p1","model");
        var b=new BpmnProcessRuntime.Ready(UUID.randomUUID(),"b","hash","org/b","p2","sandbox");
        var c=new BpmnProcessRuntime.Ready(UUID.randomUUID(),"c","hash","org/c","p3","service");
        assertEquals(List.of(a,b,c),BpmnProcessRuntime.independent(List.of(a,
            new BpmnProcessRuntime.Ready(run,"x","hash","org/x","p4","service"),
            new BpmnProcessRuntime.Ready(UUID.randomUUID(),"x","hash","ORG/A","p4","sandbox"),
            new BpmnProcessRuntime.Ready(UUID.randomUUID(),"x","hash","org/x","p1","sandbox"),
            new BpmnProcessRuntime.Ready(UUID.randomUUID(),"x","hash","org/x","p4","model"),b,c)));
    }
    private final String graph="web org.web core\ncore org.core\nother org.other";
    private Map<String,String> run(String code){
        var files=new HashMap<String,String>();
        files.put("pom.xml","trusted");
        for(String pkg:List.of("web","core","other")){
            files.put("src/main/java/org/"+pkg+"/App.java",pkg.equals("core")?code:"fixed");
            files.put("src/test/java/org/"+pkg+"/AppTest.java","test");
        }
        var keys=new TreeMap<String,String>();
        BuildModules.run(BuildModules.parse(graph),new BuildModules.Unit("a".repeat(40),files),"image",m->{throw new AssertionError();},
            (m,unit,digest)->{
                if(m.name().equals("web")){
                    assertEquals(code,unit.files().get("src/main/java/org/core/App.java"));
                    assertFalse(unit.files().containsKey("src/test/java/org/core/AppTest.java"));
                }
                keys.put(m.name(),digest);
                return new BuildModules.Proof(m.name(),digest,"receipt","PASS");
            });
        return keys;
    }
    @Test void changeInvalidatesOnlyDependentChecks(){
        var a=run("one");var b=run("two");
        assertEquals(a.get("other"),b.get("other"));
        for(String key:List.of("web","core"))assertNotEquals(a.get(key),b.get(key));
        assertEquals(a,run("one"));
    }
    @Test void rejectsCyclesOverlapAndUnknownDependencies(){
        for(String data:List.of("a pkg b\nb pkg2 a","a pkg\nb pkg.child","a pkg missing","a ../path","a id:1:main"))
            assertThrows(ApiError.class,()->BuildModules.parse(data));
    }
    @Test void independentPinnedProjectsLoadConcurrentlyAndFailureStopsConsumer(){
        String graph="one "+UUID.randomUUID()+":2:"+"a".repeat(40)+"\ntwo "+UUID.randomUUID()+":1:"+"b".repeat(40)+"\nend org.end one two";
        var both=new java.util.concurrent.CountDownLatch(2);
        var results=BuildModules.run(BuildModules.parse(graph),new BuildModules.Unit("",Map.of()),"env",m->{
            both.countDown();
            try{assertTrue(both.await(3,java.util.concurrent.TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}
            return new BuildModules.Unit(m.source().split(":")[2],Map.of());
        },(m,u,key)->new BuildModules.Proof(m.name(),key,"receipt","FAIL"));
        assertEquals(1,results.size());
    }
}
