package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.regex.Pattern;
import java.io.StringWriter;
import javax.xml.XMLConstants;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.w3c.dom.Element;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.sdd.orchestrator.bpmn.ProductGraph.*;

/** Pure preview. Both directions use the same project snapshot. Only normal graph approval writes. */
final class DiagramSync {
    static final ObjectMapper JSON=new ObjectMapper();
    record Preview(String xml,Set<String> keys,ArrayNode notes,List<String> warnings){}
    private final ProductGraphStore.Frame frame;
    private final Map<String,Node> index=new LinkedHashMap<>();
    private final Set<String> keys=new LinkedHashSet<>();
    private final ArrayNode notes=JSON.createArrayNode();
    private final List<String> warnings=new ArrayList<>();
    private final String mode,id;
    private final Element root;
    private final boolean pull,share;

    static void check(boolean ok,String reason){
        if(!ok)throw ApiError.invalid("diagram-"+reason);
    }
    static List<Element> children(Element parent){
        var out=new ArrayList<Element>();
        for(var e=parent.getFirstChild();e!=null;e=e.getNextSibling())if(e instanceof Element el)out.add(el);
        return out;
    }
    private DiagramSync(ProductGraphStore.Frame f,JsonNode input){
        frame=f;
        check(f.head().equals(input.path("head").asText())&&Objects.equals(String.valueOf(f.project()),input.path("project").asText()),"version");
        f.nodes().forEach(n->index.put(n.key(),n));
        mode=input.path("mode").asText();
        id=input.path("diagramId").asText();
        check(id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}"),"id");
        pull=input.path("direction").asText().equals("PULL");
        check(pull||input.path("direction").asText().equals("PUSH"),"direction");
        share=input.path("share").asBoolean(false);
        var old=index.get("note:"+id);
        check(old==null||old.body().startsWith("SDD-DIAGRAM/1 "+mode+"\n"),"id");
        check(pull||!f.stale().containsKey("note:"+id)||input.path("refreshed").asBoolean(),"refresh");
        root=DiagramDocument.parse(input.path("xml").asText().getBytes(UTF_8),mode);
    }
    static Preview preview(ProductGraphStore.Frame f,JsonNode input){
        var sync=new DiagramSync(f,input);
        if(sync.mode.equals("BPMN"))sync.process(input);
        else sync.draw();
        check(sync.keys.size()<=100,"size");
        if(!sync.notes.isEmpty()){
            var graph=new ProductGraph();
            graph.nodes.putAll(sync.index);
            f.stale().forEach((k,v)->graph.stale.put(k,new TreeSet<>(v)));
            var patch=JSON.createObjectNode().put("ref","diagram/"+sync.mode);
            patch.putArray("paths");
            patch.set("notes",sync.notes);
            ProductModel.validate(graph,patch);
        }
        try{
            var factory=TransformerFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET,"");
            var out=new StringWriter();
            var transform=factory.newTransformer();
            transform.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION,"yes");
            transform.transform(new DOMSource(sync.root),new StreamResult(out));
            check(out.toString().getBytes(UTF_8).length<=240000,"size");
            return new Preview(out.toString(),sync.keys,sync.notes,sync.warnings);
        }catch(TransformerException ex){throw invalid();}
    }
    private String generated(String suffix){
        return "note:sync-"+Workflow.hash(frame.project()+"|"+id+"|"+suffix).substring(0,32);
    }
    private void change(String key,String kind,String title,String body,Collection<Edge> links){
        var old=index.get(key);
        check(old==null||old.source().equals("Model")&&old.kind().equals(kind),"binding");
        if(old!=null&&old.title().equals(title)&&old.body().equals(body)&&new HashSet<>(old.links()).equals(new HashSet<>(links)))return;
        var note=notes.addObject().put("id",key.substring(5)).put("kind",kind).put("title",title)
            .put("body",body).put("baseVersion",frame.version()).put("file",old==null?"":old.file())
            .put("share",old==null?share:old.share());
        note.set("links",JSON.valueToTree(links));
        if(old!=null)note.put("expected",old.sha());
    }
    private void process(JsonNode input){
        String key=input.path("processKey").asText("");
        if(key.isEmpty())key=generated("process");
        else check(index.containsKey(key),"binding");
        var old=index.get(key);
        check(!frame.stale().containsKey(key)&& (old==null||old.kind().equals("PROCESS")),"binding");
        keys.add(key);
        var process=new ProcessDiagram(root);
        if(pull){
            check(old!=null,"missing");
            process.apply(BpmnReviewFeedback.parse(JSON,old.body()));
        }else{
            var spec=process.read();
            String body=spec.toString();
            if(old!=null&&spec.equals(BpmnReviewFeedback.parse(JSON,old.body())))body=old.body();
            change(key,"PROCESS",input.path("title").asText().strip(),body,old==null?List.of():old.links());
        }
    }

    private static final Pattern FIELD=Pattern.compile("(?:(PK)\\s+)?([A-Za-z][A-Za-z0-9_]*)\\s*:\\s*(string|integer|number|boolean)\\s*([*∗]?)");
    private record Cell(Element item,Element cell){
        String attr(String name){return item.getAttribute(name);}
        String label(){return attr(item==cell?"value":"label");}
        void label(String text){item.setAttribute(item==cell?"value":"label",text);}
        String ref(String name){return cell.getAttribute(name);}
    }
    private static final class Shape {
        final Cell cell;
        final Node old;
        final ObjectNode facts;
        String key,title;
        final Set<Edge> edges=new LinkedHashSet<>();
        Shape(Cell c,Node n,String k,ObjectNode data){
            cell=c;old=n;key=k;facts=data;
            title=n==null?"":n.title();
            if(n!=null)edges.addAll(n.links());
        }
    }
    private ObjectNode facts(Node n){
        if(n==null)return JSON.createObjectNode();
        if(n.body().startsWith("MODEL/1 "))return (ObjectNode)BpmnReviewFeedback.parse(JSON,n.body().substring(8));
        String text=n.source().equals("Model")?n.body():BpmnReviewFeedback.parse(JSON,n.body()).path("statement").asText();
        var parsed=ModelFacts.parse(n.kind(),text);
        return parsed==null?JSON.createObjectNode():parsed;
    }
    private void component(Shape s){
        var c=s.cell;
        var data=s.facts;
        if(!pull){
            var lines=c.label().strip().split("\\R",-1);
            String name=c.attr("c4Name");
            String first=lines[0].strip();
            if(!name.isBlank()&&!name.equals(s.title)&&!first.equals(name)){
                check(first.equals(s.title),"component");
                first=name;
            }
            s.title=first;
            check(!first.isBlank()&&first.length()<=200,"component");
            if(lines.length>1&&!(lines.length==2&&lines[1].equals("[Component]")&&data.isEmpty())){
                check(lines.length>=3&&lines.length<=4&&lines[1].equals("[Component]"),"component");
                var parts=lines[2].split(" · ",2);
                check(parts.length==2,"component");
                if(!lines[2].equals(data.path("system").asText()+" · "+data.path("responsibility").asText()))
                    data.put("system",parts[0].strip()).put("responsibility",parts[1].strip());
                if(lines.length==4)data.put("boundary",lines[3].strip());
            }
            for(String field:List.of("system","responsibility","boundary")){
                String value=c.attr(field);
                if(!value.isBlank()&&s.old==null&&!data.has(field))data.put(field,value);
            }
            check(s.old!=null||data.size()==3,"component");
        }
        c.item.setAttribute("c4Name",s.title);
        c.item.setAttribute("c4Type","Component");
        c.label(s.title+"\n[Component]"+(data.isEmpty()?"":"\n"+data.path("system").asText()+" · "+
            data.path("responsibility").asText()+"\n"+data.path("boundary").asText()));
    }
    private void field(Shape s,Cell parent,Map<String,String> entities){
        check(parent!=null,"field");
        var d=s.facts;
        if(!pull){
            var m=FIELD.matcher(s.cell.label().strip());
            check(m.matches(),"field");
            d.put("entity",parent.label().strip()).put("field",m.group(2)).put("type",m.group(3))
                .put("required",String.valueOf(!m.group(4).isEmpty()||m.group(1)!=null)).put("key",String.valueOf(m.group(1)!=null));
            if(s.old==null||s.title.equals(facts(s.old).path("field").asText()))s.title=m.group(2);
        }
        String entity=d.path("entity").asText();
        check(!entity.isBlank()&&entity.equals(entities.computeIfAbsent(parent.attr("id"),k->entity)),"regroup");
        parent.label(entity);
        s.cell.label((d.path("key").asBoolean()?"PK  ":"")+d.path("field").asText()+" : "+d.path("type").asText()+
            (d.path("required").asBoolean()?"  ∗":""));
    }

    private void draw(){
        var roots=root.getElementsByTagName("root");
        check(roots.getLength()==1&&root.getElementsByTagName("diagram").getLength()<=1,"page");
        var page=(Element)roots.item(0);
        var cells=new LinkedHashMap<String,Cell>();
        for(var item:children(page)){
            var cell=item.getTagName().equals("mxCell")?item:children(item).stream()
                .filter(c->c.getTagName().equals("mxCell")).findFirst().orElseThrow(ProductGraph::invalid);
            var c=new Cell(item,cell);
            check(!c.attr("id").isBlank()&&cells.put(c.attr("id"),c)==null,"id");
        }
        boolean er=mode.equals("ER");
        String kind=er?"DATA":"COMPONENT";
        var shapes=new LinkedHashMap<String,Shape>();
        var entities=new HashMap<String,String>();
        var bound=new HashMap<String,String>();
        int skipped=0;
        for(var c:cells.values()){
            if(!c.ref("vertex").equals("1"))continue;
            String cid=c.attr("id"),key=c.attr("sddKey");
            boolean fresh=key.isBlank();
            if(fresh){
                if(pull||!(er?FIELD.matcher(c.label().strip()).matches():
                    "Component".equals(c.attr("c4Type"))||c.label().contains("\n[Component]\n"))){
                    if(!er||!c.ref("style").contains("swimlane"))skipped++;
                    continue;
                }
                key=generated(cid);
                check(!index.containsKey(key),"binding");
                if(c.item==c.cell){
                    var wrapper=root.getOwnerDocument().createElement("object");
                    wrapper.setAttribute("id",cid);
                    wrapper.setAttribute("label",c.label());
                    page.replaceChild(wrapper,c.cell);
                    c.cell.removeAttribute("id");c.cell.removeAttribute("value");
                    wrapper.appendChild(c.cell);
                    c=new Cell(wrapper,c.cell);
                }
            }
            var n=index.get(key);
            check(fresh||n!=null&&kind.equals(ModelFacts.type(n.kind()))&&!frame.stale().containsKey(key),"binding");
            check(bound.put(key,cid)==null,"duplicate");
            var s=new Shape(c,n,key,facts(n));
            if(er)field(s,cells.get(c.ref("parent")),entities);
            else component(s);
            shapes.put(cid,s);
        }
        check(!shapes.isEmpty(),"empty");
        var drawn=new LinkedHashSet<List<String>>();
        for(var c:cells.values()){
            if(!"1".equals(c.ref("edge")))continue;
            String a=c.ref("source"),b=c.ref("target"),type=c.label().strip();
            var from=shapes.get(a);
            var to=shapes.get(b);
            if(from==null||to==null||!TYPES.contains(type)){skipped++;continue;}
            check(from!=to&&drawn.add(List.of(a,b,type)),"duplicate");
            var edge=new Edge(type,to.key);
            if(pull&&!from.edges.contains(edge))page.removeChild(c.item);
            if(!pull)from.edges.add(edge);
        }
        for(var entry:shapes.entrySet()){
            var s=entry.getValue();
            String a=entry.getKey();
            // Only a previously projected arrow with both endpoints still visible may be removed.
            if(!pull&&!s.cell.attr("sddLinks").isBlank()){
                JsonNode prior;
                try{prior=JSON.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(s.cell.attr("sddLinks"));}
                catch(java.io.IOException ex){throw ApiError.invalid("diagram-binding");}
                check(prior.isArray(),"binding");
                for(var e:prior){
                    var edge=new Edge(e.path("type").asText(),e.path("target").asText());
                    String b=bound.get(edge.target());
                    if(b!=null&&!drawn.contains(List.of(a,b,edge.type())))s.edges.remove(edge);
                }
            }
            if(pull)for(var e:s.edges){
                String b=bound.get(e.target());
                if(b!=null&&!drawn.contains(List.of(a,b,e.type())))arrow(page,a,b,e.type(),cells.keySet());
            }
        }
        var replacements=new HashMap<String,String>();
        if(!pull)for(var s:shapes.values()){
            if(s.old!=null&&!s.old.source().equals("Model")&&changed(s)){
                String overlay=generated("overlay:"+s.key);
                check(!index.containsKey(overlay),"binding");
                replacements.put(s.key,overlay);
                s.edges.add(new Edge("documents",s.key));
                warnings.add("Сохранится отдельный объект модели со ссылкой на принятую редакцию · "+s.title);
            }
        }
        for(var s:shapes.values()){
            String target=replacements.getOrDefault(s.key,s.key);
            check(keys.add(target),"duplicate");
            s.cell.item.setAttribute("sddKey",target);
            var links=new LinkedHashSet<Edge>();
            for(var e:s.edges){
                String dest=e.target().equals(s.key)?s.key:replacements.getOrDefault(e.target(),e.target());
                links.add(new Edge(e.type(),dest));
            }
            if(!pull&&(s.old==null||s.old.source().equals("Model")||!target.equals(s.key))&&
               (changed(s)||!links.equals(s.edges))){
                check(!s.facts.isEmpty(),"component");
                change(target,kind,s.title,"MODEL/1 "+s.facts,links);
            }
            s.cell.item.setAttribute("sddLinks",JSON.valueToTree(s.edges.stream().filter(e->bound.containsKey(e.target())&&!e.target().equals(s.key))
                .map(e->new Edge(e.type(),replacements.getOrDefault(e.target(),e.target()))).toList()).toString());
        }
        if(skipped>0)warnings.add("Только на рисунке · "+skipped+" фигур или связей без однозначной привязки.");
    }
    private boolean changed(Shape s){
        return s.old==null||!s.title.equals(s.old.title())||!s.facts.equals(facts(s.old))||
            !s.edges.equals(new LinkedHashSet<>(s.old.links()));
    }
    private void arrow(Element page,String a,String b,String type,Set<String> ids){
        var arrow=root.getOwnerDocument().createElement("mxCell");
        String eid="edge-"+Workflow.hash(a+"|"+b+"|"+type).substring(0,20);
        check(!ids.contains(eid),"id");
        arrow.setAttribute("id",eid);
        arrow.setAttribute("edge","1");arrow.setAttribute("parent","1");
        arrow.setAttribute("source",a);arrow.setAttribute("target",b);
        arrow.setAttribute("value",type);
        arrow.setAttribute("style","edgeStyle=orthogonalEdgeStyle;endArrow=open;dashed=1;");
        var geometry=root.getOwnerDocument().createElement("mxGeometry");
        geometry.setAttribute("relative","1");geometry.setAttribute("as","geometry");
        arrow.appendChild(geometry);page.appendChild(arrow);
    }
}
