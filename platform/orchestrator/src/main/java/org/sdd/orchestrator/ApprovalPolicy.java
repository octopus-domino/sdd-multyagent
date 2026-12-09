package org.sdd.orchestrator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Доверенная матрица: проверяемая конфигурация, без произвольных выражений и исполняемых скриптов. */
public final class ApprovalPolicy {
    /** Ролевые полномочия людей назначаются оператором IAM/пилота, не матрицей. */
    public static final List<String> ROLES=List.of("product","analyst","architect","lead","developer","peer","qa","sdet","devops","operations","security");
    /** Правила по всем логическим артефактам. */
    public record Rule(String owner,List<String> reviewers,boolean architectureReviewer,boolean externalReviewer,boolean securityReviewer,
                       String mode,int dueHours,int reminderMinutes,int escalationHours,String escalationRole,boolean delegation) {}
    /** Настройки назначения и матрица; опубликованные версии неизменяемы. */
    public record Config(Map<String,Rule> rules,Map<String,String> assignees) {}
    /** Выбранная DMN ветвь с явно определёнными ролями. */
    public record Route(String type,String owner,List<String> reviewers,String mode,int dueHours,int reminderMinutes,
                        int escalationHours,String escalationRole,boolean delegation,boolean externalEvidence) {}
    /** Минимальные правила, исключающие удаление независимого QA/ИТ-лида через настройку. */
    private static Rule floor(String owner,String... reviewers) {
        return new Rule(owner,List.of(reviewers),false,false,false,"PARALLEL",24,60,4,"lead",true);
    }
    private static Rule securityFloor(String owner,String... reviewers) {
        return new Rule(owner,List.of(reviewers),false,false,true,"PARALLEL",24,60,4,"lead",true);
    }
    /** Базовая политика — проект для публикации ответственным человеком. */
    public static Map<String,Rule> defaults() {
        Map<String,Rule> rules=new LinkedHashMap<>();
        rules.put("STORY",floor("product","analyst"));
        rules.put("REQUIREMENTS",floor("analyst","architect","qa"));
        rules.put("ARCHITECTURE",securityFloor("architect","lead"));
        rules.put("ARCHITECTURE_MODEL",securityFloor("architect","lead"));
        rules.put("API",securityFloor("architect","analyst","developer","qa","sdet"));
        rules.put("TEST_PLAN",floor("qa","analyst"));
        rules.put("CONTRACT_TESTS",floor("sdet","qa"));
        rules.put("IMPLEMENTATION_PLAN",floor("lead","developer"));
        rules.put("CODE",new Rule("lead",List.of("peer","qa"),true,false,true,"PARALLEL",24,60,4,"lead",true));
        rules.put("AUTOTESTS",floor("sdet","qa","lead"));
        rules.put("QUALITY_REVIEW",floor("qa","lead"));
        rules.put("DEVELOPER_REVIEW",floor("peer","lead"));
        rules.put("ARCHITECTURE_REVIEW",floor("architect","lead"));
        rules.put("PR_REVIEW",floor("lead","peer","qa"));
        rules.put("DEPLOYMENT",securityFloor("devops","lead","operations"));
        rules.put("RUNBOOK",floor("operations","devops"));
        rules.put("RELEASE_REVIEW",floor("lead","qa","devops","operations"));
        return java.util.Collections.unmodifiableMap(rules);
    }
    /** Проверяет структуру, обязательный минимум и существование полномочий назначенных людей. */
    public static void validate(Config config,Map<String,Set<String>> directory) {
        require(config!=null&&config.rules()!=null&&config.assignees()!=null&&config.rules().keySet().equals(defaults().keySet()),"policy-types");
        for(var entry:config.assignees().entrySet()) {
            require(ROLES.contains(entry.getKey())&&entry.getValue()!=null&&directory.getOrDefault(entry.getValue(),Set.of()).contains(entry.getKey()),"assignee-not-eligible");
        }
        for(var entry:defaults().entrySet()) {
            String type=entry.getKey();
            Rule min=entry.getValue(),r=config.rules().get(type);
            require(r!=null&&min.owner().equals(r.owner())&&r.reviewers()!=null&&r.reviewers().containsAll(min.reviewers()),"mandatory-roles");
            require(!min.architectureReviewer()||r.architectureReviewer(),"mandatory-architect");
            require(!min.securityReviewer()||r.securityReviewer(),"mandatory-security");
            require(List.of("PARALLEL","SEQUENTIAL").contains(r.mode())&&r.dueHours()>=1&&r.dueHours()<=720
                    &&r.reminderMinutes()>=0&&r.reminderMinutes()<=r.dueHours()*60
                    &&r.escalationHours()>=0&&r.escalationHours()<=720&&ROLES.contains(r.escalationRole()),"policy-limits");
            require(r.reviewers().size()<=ROLES.size()&&new TreeSet<>(r.reviewers()).size()==r.reviewers().size()
                    &&ROLES.containsAll(r.reviewers())&&!r.reviewers().contains(r.owner()),"reviewer-roles");
            require(!(r.architectureReviewer()&&"architect".equals(r.owner())),"conditional-owner");
            for(boolean arch:List.of(false,true)) for(boolean external:List.of(false,true)) for(boolean security:List.of(false,true)) {
                Route route=route(type,r,arch,external,security);
                List<String> actors=new ArrayList<>();
                for(String role:participants(route)) {
                    String actor=config.assignees().get(role);
                    require(actor!=null&&directory.getOrDefault(actor,Set.of()).contains(role),"assignee-required");
                    require(!actors.contains(actor),"independent-assignees-required");
                    String author=config.assignees().get(producer(type));
                    require(!actor.equals(author)||role.equals(route.owner())&&role.equals(producer(type)),"approval-self-review");
                    actors.add(actor);
                }
                require(config.assignees().containsKey(r.escalationRole()),"escalation-assignee-required");
            }
        }
    }
    /** Роль цифрового автора; история создаётся отдельным человеком. */
    public static String producer(String type) {
        return switch(type) {
            case "STORY"->"story"; case "REQUIREMENTS"->"analyst";
            case "ARCHITECTURE","ARCHITECTURE_MODEL","API","ARCHITECTURE_REVIEW"->"architect";
            case "TEST_PLAN","QUALITY_REVIEW"->"qa"; case "CONTRACT_TESTS","AUTOTESTS"->"sdet";
            case "IMPLEMENTATION_PLAN","PR_REVIEW","RELEASE_REVIEW"->"lead";
            case "CODE","DEVELOPER_REVIEW"->"developer"; case "DEPLOYMENT"->"devops"; case "RUNBOOK"->"operations";
            default->throw new IllegalArgumentException("artifact-type");
        };
    }
    /** Расчёт ожидаемой строки DMN; результат движка сравнивается с этой политикой. */
    public static Route route(String type,Rule rule,boolean arch,boolean external,boolean security) {
        List<String> reviewers=new ArrayList<>(rule.reviewers());
        if(arch&&rule.architectureReviewer()&&!reviewers.contains("architect")) reviewers.add("architect");
        if((external&&rule.externalReviewer()||security&&rule.securityReviewer())&&!reviewers.contains("security")&&!"security".equals(rule.owner())) reviewers.add("security");
        boolean manual=external&&List.of("ARCHITECTURE","ARCHITECTURE_MODEL","API").contains(type);
        return new Route(type,rule.owner(),List.copyOf(reviewers),rule.mode(),rule.dueHours(),rule.reminderMinutes(),
                rule.escalationHours(),rule.escalationRole(),rule.delegation(),manual);
    }
    /** Владелец утверждает после всех независимых согласующих. */
    public static List<String> participants(Route route) {
        List<String> roles=new ArrayList<>(route.reviewers());roles.add(route.owner());return List.copyOf(roles);
    }
    /** Детерминированная идентификация версии: допустимые значения не содержат XML/UEL. */
    public static String key(UUID id) {return "approval_"+id.toString().replace("-","");}
    /** Генерирует стандартную таблицу DMN для четырёх входов и выбранного маршрута. */
    public static String dmn(UUID id,Config config) {
        String key=key(id);
        StringBuilder b=new StringBuilder("""
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/DMN/20151101" id="definitions" name="Approval matrix" namespace="urn:sdd:approval">
            <decision id="%s" name="Artifact approval">
            <decisionTable id="table" hitPolicy="UNIQUE">
              <input id="type"><inputExpression id="expr_type" typeRef="string"><text>artifactType</text></inputExpression></input>
              <input id="arch"><inputExpression id="expr_arch" typeRef="string"><text>architectureImpact</text></inputExpression></input>
              <input id="external"><inputExpression id="expr_external" typeRef="string"><text>externalApproval</text></inputExpression></input>
              <input id="security"><inputExpression id="expr_security" typeRef="string"><text>securityImpact</text></inputExpression></input>
              <output id="route" name="routeKey" typeRef="string"/>
              <output id="ownerRole" name="ownerRole" typeRef="string"/>
              <output id="reviewerRoles" name="reviewerRoles" typeRef="string"/>
              <output id="mode" name="mode" typeRef="string"/>
              <output id="dueHours" name="dueHours" typeRef="string"/>
              <output id="reminderMinutes" name="reminderMinutes" typeRef="string"/>
              <output id="escalationHours" name="escalationHours" typeRef="string"/>
              <output id="escalationRole" name="escalationRole" typeRef="string"/>
              <output id="delegation" name="delegation" typeRef="string"/>
              <output id="externalEvidence" name="externalEvidence" typeRef="string"/>
            """.formatted(key));
        int index=0;
        for(String type:defaults().keySet()) for(boolean arch:List.of(false,true)) for(boolean external:List.of(false,true)) for(boolean security:List.of(false,true)) {
            Route route=route(type,config.rules().get(type),arch,external,security);
            b.append("<rule id=\"r").append(++index).append("\">");
            for(String input:List.of(type,Boolean.toString(arch),Boolean.toString(external),Boolean.toString(security)))
                b.append("<inputEntry><text>\"").append(input).append("\"</text></inputEntry>");
            for(String output:List.of(routeKey(route),route.owner(),String.join(",",route.reviewers()),route.mode(),
                    Integer.toString(route.dueHours()),Integer.toString(route.reminderMinutes()),Integer.toString(route.escalationHours()),
                    route.escalationRole(),Boolean.toString(route.delegation()),Boolean.toString(route.externalEvidence())))
                b.append("<outputEntry><text>\"").append(output).append("\"</text></outputEntry>");
            b.append("</rule>\n");
        }
        return b.append("</decisionTable></decision></definitions>\n").toString();
    }
    /** Маршрут содержит весь набор параметров, поэтому DMN закрепляет не только тип. */
    public static String routeKey(Route r) {
        return Workflow.hash(r.type()+"|"+r.owner()+"|"+String.join(",",r.reviewers())+"|"+r.mode()+"|"+
            r.dueHours()+"|"+r.reminderMinutes()+"|"+r.escalationHours()+"|"+r.escalationRole()+"|"+r.delegation()+"|"+r.externalEvidence());
    }
    /** Две безопасные BPMN схемы; пользователь управляет только конфигурацией. */
    public static String bpmn(UUID id,boolean sequential) {
        String key=key(id)+(sequential?"_sequential":"_parallel");
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" targetNamespace="urn:sdd:approval">
              <process id="%s" name="Artifact approval" isExecutable="true">
                <startEvent id="start"/>
                <sequenceFlow id="s1" sourceRef="start" targetRef="review"/>
                <userTask id="review" name="Specialist review" flowable:assignee="${reviewer}">
                  <multiInstanceLoopCharacteristics isSequential="%s" flowable:collection="reviewers" flowable:elementVariable="reviewer"/>
                </userTask>
                <sequenceFlow id="s2" sourceRef="review" targetRef="owner"/>
                <userTask id="owner" name="Owner approval" flowable:assignee="${owner}"/>
                <sequenceFlow id="s3" sourceRef="owner" targetRef="end"/>
                <endEvent id="end"/>
              </process>
              <bpmndi:BPMNDiagram id="diagram">
                <bpmndi:BPMNPlane id="plane" bpmnElement="%s">
                  <bpmndi:BPMNShape id="shape_start" bpmnElement="start"><dc:Bounds x="40" y="82" width="36" height="36"/></bpmndi:BPMNShape>
                  <bpmndi:BPMNShape id="shape_review" bpmnElement="review"><dc:Bounds x="130" y="60" width="150" height="80"/></bpmndi:BPMNShape>
                  <bpmndi:BPMNShape id="shape_owner" bpmnElement="owner"><dc:Bounds x="340" y="60" width="150" height="80"/></bpmndi:BPMNShape>
                  <bpmndi:BPMNShape id="shape_end" bpmnElement="end"><dc:Bounds x="550" y="82" width="36" height="36"/></bpmndi:BPMNShape>
                  <bpmndi:BPMNEdge id="edge_s1" bpmnElement="s1"><di:waypoint x="76" y="100"/><di:waypoint x="130" y="100"/></bpmndi:BPMNEdge>
                  <bpmndi:BPMNEdge id="edge_s2" bpmnElement="s2"><di:waypoint x="280" y="100"/><di:waypoint x="340" y="100"/></bpmndi:BPMNEdge>
                  <bpmndi:BPMNEdge id="edge_s3" bpmnElement="s3"><di:waypoint x="490" y="100"/><di:waypoint x="550" y="100"/></bpmndi:BPMNEdge>
                </bpmndi:BPMNPlane>
              </bpmndi:BPMNDiagram>
            </definitions>
            """.formatted(key,sequential,key);
    }
    /** Условия запрета не зависят от UI. */
    private static void require(boolean valid,String code) {if(!valid)throw new IllegalArgumentException(code);}
    private ApprovalPolicy() {}
}
