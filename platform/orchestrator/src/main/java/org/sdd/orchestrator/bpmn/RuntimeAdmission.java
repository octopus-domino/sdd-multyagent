package org.sdd.orchestrator.bpmn;

import java.io.StringReader;
import java.util.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;

/**
 * Actual provider admission, independent of the UI operation catalog.
 * First profile is deliberately read-only: no real product approval or delivery.
 */
public final class RuntimeAdmission {
    public static final String PROFILE="KANEO_READ_ONLY_V1";
    public static final String WORKER="sdd-bpmn-worker";
    private RuntimeAdmission(){}
    public static List<Definition> definitions(){
        return List.of(
            new Definition("kaneo.story.read",1,Set.of(Kind.SERVICE),Set.of("storyId"),Set.of("story","revision")),
            new Definition("human.work",1,Set.of(Kind.HUMAN),Set.of("task","inputs"),Set.of("artifact")));
    }
    public record Issue(String activity,String message){}
    public record Check(boolean ready,List<Issue> issues,List<String> requiredInputs){}
    public static Check check(String xml){
        List<Issue> issues=new ArrayList<>();Set<String> produced=new LinkedHashSet<>(),inputs=new LinkedHashSet<>();
        try{
            var factory=DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);factory.setXIncludeAware(false);factory.setExpandEntityReferences(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            var parser=factory.newDocumentBuilder();parser.setErrorHandler(new DefaultHandler());
            var doc=parser.parse(new InputSource(new StringReader(AuthoringXml.check(xml))));
            var nodes=doc.getElementsByTagNameNS(DraftProcessCompiler.BPMN,"*");
            var keys=new HashMap<String,Definition>();for(var d:definitions())keys.put(d.key(),d);
            for(int i=0;i<nodes.getLength();i++){
                Element e=(Element)nodes.item(i);String type=e.getLocalName(),id=e.getAttribute("id");
                if("callActivity".equals(type)){
                    issues.add(new Issue(id,"Подпроцесс требует явно закреплённой версии и сопоставления входов/выходов; публикация пакета ещё не допущена."));
                }else if(type.endsWith("Task")){
                    String key=e.getAttributeNS(DraftProcessCompiler.SDD,"operationKey");
                    if(!keys.containsKey(key))issues.add(new Issue(id,"Исполнитель операции "+(key.isBlank()?"не задана":key)+" не допущен к реальному запуску."));
                }else if("subProcess".equals(type))issues.add(new Issue(id,"Вложенный процесс пока вне исполняемого профиля."));
            }
            if(issues.isEmpty()){
                // A fixed server assignment for this technical profile; never arbitrary identities from XML.
                var compiled=new DraftProcessCompiler(definitions()).compileQueued(xml,"Admission",Map.of("analyst","analyst-reviewer"));
                for(Node n:compiled.nodes().values()){
                    for(String variable:n.outputs().values()){
                        if(variable.equals(DraftProcessCompiler.variable("storyId")))
                            issues.add(new Issue(n.activityId(),"Нельзя изменять идентификатор исходной истории."));
                    }
                    produced.addAll(n.outputs().values());
                }
                for(Node n:compiled.nodes().values())inputs.addAll(n.inputs().values());
                inputs.removeAll(produced);
                if(compiled.nodes().isEmpty())issues.add(new Issue("","Нужен хотя бы один рабочий шаг."));
                if(compiled.nodes().values().stream().noneMatch(n->n.operationKey().equals("kaneo.story.read")))
                    issues.add(new Issue("","Профиль допускает только проверку чтения истории Kaneo."));
                if(!Set.of(DraftProcessCompiler.variable("storyId")).containsAll(inputs))
                    issues.add(new Issue("","Внешние входы профиля ограничены идентификатором истории Kaneo. Остальные входы должны быть получены из шагов модели."));
            }
        }catch(RuntimeException invalid){issues.add(new Issue("","Модель не соответствует ограниченному профилю исполнения: "+safeReason(invalid)));}
        catch(Exception invalid){issues.add(new Issue("","Некорректный BPMN-черновик."));}
        return new Check(issues.isEmpty(),List.copyOf(issues),inputs.contains(DraftProcessCompiler.variable("storyId"))?List.of("storyId"):List.of());
    }
    private static String safeReason(RuntimeException error){
        String s=error.getMessage();return s!=null&&s.matches("[a-zA-Z0-9 -]{1,120}")?s:"проверьте типы шагов, связи и сопоставления";
    }
}
