package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.ApiError;

/** Curated, independent role and skill registries. A project may select, never supply, executable instructions. */
public final class PracticeCatalog {
    private PracticeCatalog(){}
    public record Role(String version,String mission,List<String> outputs){
        public Role{outputs=List.copyOf(outputs);}
        String contract(String name){return "Роль "+name+". Версия: "+version+". "+mission+
            " Ответственность за артефакты — "+String.join(", ",outputs)+". Работай в рамках задания BPMN и полномочий роли.";}
    }
    public record Skill(String version,String role,String instruction,boolean optional){}
    public record Project(String purpose,String technology,List<String> extras,Map<String,Role> roles,Map<String,Skill> skills){
        public Project{extras=List.copyOf(extras);roles=Map.copyOf(roles);skills=Map.copyOf(skills);}
        public Map<String,String> contracts(){
            var out=new TreeMap<String,String>();
            roles.forEach((key,role)->out.put(key,role.contract(key)));
            return out;
        }
        public List<String> select(String role,String type,String operation){
            var selected=new ArrayList<String>();
            if(!Set.of("review","consultation").contains(operation)){
                var skill=skills.get(type);
                if(skill==null||!skill.role().equals(role))throw ApiError.invalid("bpmn-skill-role");
                selected.add(type);
            }
            if(!"produce".equals(operation))selected.add(operation);
            selected.addAll(extras);
            return List.copyOf(selected);
        }
        String instructions(List<String> selected){
            var out=new StringBuilder();
            for(String key:selected){
                Skill skill=skills.get(key);
                out.append("\n").append(key).append(" v").append(skill.version()).append(" — ").append(skill.instruction());
            }
            return out.toString();
        }
    }
    private static <T> Map<String,T> read(String resource,Class<T> type){
        var mapper=new ObjectMapper();
        try(var in=PracticeCatalog.class.getResourceAsStream("/practice/"+resource+".json")){
            return Map.copyOf(mapper.readValue(in,mapper.getTypeFactory().constructMapType(TreeMap.class,String.class,type)));
        }catch(Exception e){throw new IllegalStateException("Invalid "+resource,e);}
    }
    static final Map<String,Role> ROLES=read("roles",Role.class);
    static final Map<String,Skill> SKILLS=read("skills",Skill.class);
    static Project bind(String purpose,String technology,List<String> extras){
        if(new HashSet<>(extras).size()!=extras.size()||extras.stream().anyMatch(k->!SKILLS.containsKey(k)||!SKILLS.get(k).optional()))
            throw ApiError.invalid("bpmn-project-skills");
        var selected=new TreeMap<String,Skill>();
        SKILLS.forEach((key,s)->{if(!s.optional()||extras.contains(key))selected.put(key,s);});
        return new Project(purpose,technology,extras,ROLES,selected);
    }
    static Project calculator(){
        return bind("Калькулятор. Уточнить операции, отрицательные и дробные значения, точность, округление, деление на ноль и требования к UI. API — NEW.",
            "Java 21, Maven, Spring Boot, REST, OpenAPI 3.0.3, JUnit 5. Для десятичной арифметики рассмотреть BigDecimal.",List.of("boundaries"));
    }
}
