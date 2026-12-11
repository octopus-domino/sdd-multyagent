package org.sdd.orchestrator;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.*;
import static org.junit.jupiter.api.Assertions.*;
class BpmnPackageCompilerTest {
 private static String xml(String id,String body){return "<bpmn:definitions xmlns:bpmn=\"http://www.omg.org/spec/BPMN/20100524/MODEL\" xmlns:sdd=\"urn:sdd:bpmn:authoring:1\" targetNamespace=\"urn:test\"><bpmn:process id=\""+id+"\" isExecutable=\"false\">"+body+"</bpmn:process></bpmn:definitions>";}
 private static BpmnPackageCompiler.Source source(String key,String xml){return new BpmnPackageCompiler.Source(UUID.randomUUID(),key,2,Workflow.hash(xml),xml);}
 @Test void childReadsParentInputAndDoesNotUseLatestDefinition(){
  var parent=source("root",xml("root","""
    <bpmn:startEvent id="start"/><bpmn:callActivity id="call" calledElement="child"
     sdd:callInputs='[{"port":"localStory","source":"storyId"}]'
     sdd:callOutputs='[{"port":"localText","target":"story"},{"port":"localRev","target":"storyRevision"}]'/>
    <bpmn:endEvent id="end"/>
    <bpmn:sequenceFlow id="a" sourceRef="start" targetRef="call"/>
    <bpmn:sequenceFlow id="b" sourceRef="call" targetRef="end"/>
    """));
  var child=source("child",xml("child","""
    <bpmn:startEvent id="start"/>
    <bpmn:serviceTask id="read" sdd:executorKind="SERVICE" sdd:operationKey="kaneo.story.read" sdd:operationRevision="1"
     sdd:inputMappings='[{"port":"storyId","source":"localStory"}]'
     sdd:outputMappings='[{"port":"story","target":"localText"},{"port":"revision","target":"localRev"}]'/>
    <bpmn:endEvent id="end" sdd:endOutcome="SUCCESS"/>
    <bpmn:sequenceFlow id="a" sourceRef="start" targetRef="read"/>
    <bpmn:sequenceFlow id="b" sourceRef="read" targetRef="end"/>
    """));
  var flat=new BpmnPackageCompiler().expand(parent,List.of(parent,child));
  assertTrue(flat.origins().values().stream().anyMatch(x->x.draftId().equals(child.id())&&x.version()==2));
  var compiled=new DraftProcessCompiler(RuntimeAdmission.definitions()).compileQueued(flat.xml(),"PinnedPackage",Map.of());
  var node=compiled.nodes().values().stream().findFirst().orElseThrow();
  assertEquals(DraftProcessCompiler.variable("storyId"),node.inputs().get("storyId"));
  assertEquals(DraftProcessCompiler.variable("story"),node.outputs().get("story"));
  assertThrows(IllegalArgumentException.class,()->new BpmnPackageCompiler().expand(parent,List.of(parent)));
  var invalid=source("root",parent.xml().replace("calledElement=\"child\"","calledElement=\"root\""));
  assertThrows(IllegalArgumentException.class,()->new BpmnPackageCompiler().expand(invalid,List.of(invalid,child)));
 }
}
