package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="sdd.bpmn.authoring.enabled",havingValue="true")
public final class TemplateCatalog {
    public record Template(String id,String name,String description,String category,String status,List<String> children,int tasks,List<String> roles,int revision){}
    private final Map<String,Template> definitions;
    private final Map<String,String> xml;
    public TemplateCatalog(ObjectMapper mapper) throws IOException {
        var items=new ClassPathResource("bpmn-library/catalog.json");
        Template[] source;
        try(var in=items.getInputStream()){source=mapper.readValue(in,Template[].class);}
        Map<String,Template> result=new LinkedHashMap<>();Map<String,String> contents=new LinkedHashMap<>();
        for(Template t:source){
            Input.identifier(t.id());
            if(t.revision()<1||t.children()==null||result.putIfAbsent(t.id(),t)!=null)throw new IllegalStateException("Invalid template catalog");
            try(var in=new ClassPathResource("bpmn-library/"+t.id()+".bpmn").getInputStream()){
                contents.put(t.id(),AuthoringXml.check(new String(in.readNBytes(240001),StandardCharsets.UTF_8)));
            }
        }
        definitions=Collections.unmodifiableMap(result);xml=Map.copyOf(contents);
        for(String id:definitions.keySet())packageFor(id);
    }
    public List<Template> list(){return List.copyOf(definitions.values());}
    public Template get(String id){var t=definitions.get(id);if(t==null)throw ApiError.invalid("bpmn-template-not-found");return t;}
    public String xml(String id){get(id);return xml.get(id);}
    public List<Template> packageFor(String id){var order=new LinkedHashMap<String,Template>();visit(id,order,new HashSet<>());return List.copyOf(order.values());}
    private void visit(String id,Map<String,Template> order,Set<String> active){
        if(active.contains(id))throw new IllegalStateException("Cyclic template catalog");
        if(order.containsKey(id))return;
        var t=get(id);order.put(id,t);active.add(id);for(String child:t.children())visit(child,order,active);active.remove(id);
    }
}
