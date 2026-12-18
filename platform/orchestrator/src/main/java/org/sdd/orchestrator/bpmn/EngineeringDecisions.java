package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;

/** Bounded string decision tables. Validate conflicts against the entire input domain.
 * No expression interpreter, URL resolution, user commands or permission changes.
 * Simulation and dispatch invoke the same decision function. */
public final class EngineeringDecisions {
    private EngineeringDecisions(){}
    public record Row(String id,String stage,String risk,String change,String phase,String generation,
                      String review,String reuse,String check,String method){}
    public record Facts(String stage,String risk,String change,String phase){}
    public record Choice(int version,String digest,Facts facts,Row rule,List<String> controls,List<String> steps,String hitPolicy,List<String> matches){
        boolean expert(){return "EXPERT".equals(rule.generation());}
        boolean fresh(){return "FRESH".equals(rule.reuse());}
        boolean enabled(){return !rule.id().equals("default")||!rule.method().equals("NONE");}
        String instruction(){
            if(!enabled())return "";
            String check=switch(rule.check()){
                case "TRACE"->"Сопоставь каждое изменение с исходным требованием и проверкой. Не выдумывай связи.";
                case "FAILURE"->"Проверь отказы, отрицательный пример, восстановление и наблюдаемость.";
                case "COMPATIBILITY"->"Проверь совместимость с принятой редакцией, потребителями и данными.";
                default->"";
            };
            String method=MethodLibrary.instruction(rule.method());
            return (method+" "+check).strip();
        }
        Map<String,Object> attach(Map<String,Object> inference,ObjectMapper mapper,String raw,JsonNode data){
            var info=new LinkedHashMap<>(inference);
            info.put("decision",this);
            MethodExecution.attach(info,this,mapper,raw,data);
            if(rule.check().equals("AUDIT"))info.put("control",DecisionChecks.run(this,BpmnReviewFeedback.parse(mapper,raw),
                data.path("previousArtifact"),data.path("acceptedDependencies"),info));
            return Map.copyOf(info);
        }
    }
    private static final Row DEFAULT=new Row("default","*","*","*","*","AUTO","AUTO","SAFE","BASE","NONE");
    private static final Set<String> STAGES=BpmnProductOperations.artifactTypes();
    private static final Set<String> RISKS=Set.of("STANDARD","MEDIUM","HIGH");
    private static final Set<String> CHANGES=Set.of("JAVA","TEST","UI","API","OPS","DOCUMENT","MIXED");
    private static final Set<String> PHASES=Set.of("CREATE","REWORK","REVIEW");
    static final Map<String,String> METHODS=MethodLibrary.stages();
    private static void require(boolean valid){if(!valid)throw ApiError.invalid("bpmn-decision-invalid");}
    static String policy(String name){
        require(Set.of("FIRST","UNIQUE","PRIORITY","COLLECT").contains(name));
        return name;
    }
    private static boolean accepts(String test,String value){
        return test.equals("*")||test.equals(value)||test.indexOf(',')>=0&&Arrays.asList(test.split(",")).contains(value);
    }
    private static String merge(String left,String right,String fallback){
        if(left.equals(fallback))return right;
        if(!right.equals(fallback)&&!left.equals(right))throw ApiError.invalid("bpmn-decision-conflict");
        return left;
    }
    private static Row collect(Row a,Row b){
        return new Row(a.id(),a.stage(),a.risk(),a.change(),a.phase(),
            merge(a.generation(),b.generation(),"AUTO"),merge(a.review(),b.review(),"AUTO"),
            merge(a.reuse(),b.reuse(),"SAFE"),merge(a.check(),b.check(),"BASE"),merge(a.method(),b.method(),"NONE"));
    }
    static final List<List<String>> ORDER=List.of(List.of("EXPERT","AUTO"),List.of("EXPERT","architect","qa","lead","developer","AUTO"),
        List.of("FRESH","SAFE"),List.of("TRACE_GATE","FAILURE_GATE","AUDIT","TRACE","FAILURE","COMPATIBILITY","BASE"));
    private static int priority(Row r){
        int score=0,i=0;
        for(String output:List.of(r.generation(),r.review(),r.reuse(),r.check())){
            var values=ORDER.get(i++);score=score*values.size()+values.indexOf(output);
        }
        return score;
    }
    private static boolean match(Row r,Facts f){
        return accepts(r.stage(),f.stage())&&accepts(r.risk(),f.risk())&&accepts(r.change(),f.change())&&accepts(r.phase(),f.phase());
    }
    private static String value(JsonNode n,String key,Set<String> domain,boolean wildcard){
        String v=Input.text(n,key,48);
        if(wildcard&&Set.of("risk","change").contains(key)&&v.contains(",")){
            var values=v.split(",",-1);
            require(new HashSet<>(List.of(values)).size()==values.length&&domain.containsAll(List.of(values)));
        }else require(wildcard&&"*".equals(v)||domain.contains(v));return v;
    }
    private static Facts facts(JsonNode n,boolean wildcard){
        return new Facts(value(n,"stage",STAGES,wildcard),value(n,"risk",RISKS,wildcard),
            value(n,"change",CHANGES,wildcard),value(n,"phase",PHASES,wildcard));
    }
    public static List<Row> parse(JsonNode table){return parse(table,"FIRST");}
    static List<Row> parse(JsonNode table,String policy){
        policy(policy);
        if(table.isMissingNode())return List.of();
        require(table.isArray()&&table.size()<=128);
        var ids=new HashSet<String>();
        var rows=new ArrayList<Row>();
        for(var item:table){
            require(item.isObject());
            Input.only((ObjectNode)item,"id","stage","risk","change","phase","generation","review","reuse","check","method");
            String id=Input.text(item,"id",48);
            require(id.matches("[A-Za-z][A-Za-z0-9_-]{0,47}")&&!id.equals("default")&&ids.add(id));
            Facts f=facts(item,true);
            String method=Input.text(item,"method",24);
            require(method.equals("NONE")||f.stage().equals(METHODS.get(method))&&"CREATE".equals(f.phase()));
            String review=value(item,"review",Set.of("AUTO","EXPERT","architect","qa","lead","developer"),false);
            if(!Set.of("AUTO","EXPERT").contains(review)){
                require("REVIEW".equals(f.phase())&&allowed(f.stage(),review));
            }
            String generation=value(item,"generation",Set.of("AUTO","EXPERT"),false);
            String reuse=value(item,"reuse",Set.of("SAFE","FRESH"),false);
            String check=value(item,"check",Set.of("BASE","TRACE","FAILURE","COMPATIBILITY","AUDIT","TRACE_GATE","FAILURE_GATE"),false);
            if(check.endsWith("_GATE"))require("REVIEW".equals(f.phase())&&review.equals("AUTO")&&
                (!check.equals("FAILURE_GATE")||f.stage().equals("automated-tests")));
            require(!"REVIEW".equals(f.phase())||generation.equals("AUTO"));
            require(!Set.of("CREATE","REWORK").contains(f.phase())||review.equals("AUTO")&&reuse.equals("SAFE"));
            // A completely shadowed rule is a configuration error, including coverage by a union of earlier rows.
            boolean reachable=false;
            outer:for(String stage:STAGES)for(String risk:RISKS)for(String change:CHANGES)for(String phase:PHASES){
                if(!accepts(f.stage(),stage)||!accepts(f.risk(),risk)||!accepts(f.change(),change)||!accepts(f.phase(),phase))continue;
                Facts sample=new Facts(stage,risk,change,phase);
                if(rows.stream().noneMatch(r->match(r,sample))){reachable=true;break outer;}
            }
            if(!reachable&&policy.equals("FIRST"))throw ApiError.invalid("bpmn-decision-shadowed");
            rows.add(new Row(id,f.stage(),f.risk(),f.change(),f.phase(),generation,review,reuse,check,method));
        }
        if(!policy.equals("FIRST")){
            for(String stage:STAGES)for(String risk:RISKS)for(String change:CHANGES)for(String phase:PHASES){
                var facts=new Facts(stage,risk,change,phase);
                resolve(rows,facts,policy,new ArrayList<>());
            }
        }
        return List.copyOf(rows);
    }
    static boolean allowed(String stage,String role){
        return switch(stage){
            case "code"->Set.of("architect","qa").contains(role);
            case "api"->"lead".equals(role);
            case "architecture","automated-tests"->"developer".equals(role);
            case "deployment"->"architect".equals(role);
            default->false;
        };
    }
    static String change(JsonNode doc,JsonNode previous){
        var paths=new TreeSet<String>();
        doc.path("files").fieldNames().forEachRemaining(paths::add);
        previous.path("files").fieldNames().forEachRemaining(paths::add);
        var kinds=new HashSet<String>();
        for(String path:paths){
            if(doc.path("files").path(path).equals(previous.path("files").path(path)))continue;
            String name=path.toLowerCase(Locale.ROOT);
            kinds.add(name.startsWith("src/test/")?"TEST":name.endsWith(".java")?"JAVA":
                name.endsWith(".js")||name.endsWith(".html")||name.endsWith(".css")?"UI":
                name.endsWith("openapi.json")?"API":name.endsWith(".sh")||name.endsWith(".sql")||name.endsWith("dockerfile")?"OPS":"DOCUMENT");
        }
        if(!doc.path("apiChange").equals(previous.path("apiChange"))&&Set.of("NEW","MODIFIED").contains(doc.path("apiChange").asText()))kinds.add("API");
        return kinds.isEmpty()?"DOCUMENT":kinds.size()==1?kinds.iterator().next():"MIXED";
    }
    static String inputs(JsonNode data){
        if(data.has("previousArtifact"))return change(data.path("previousArtifact"),com.fasterxml.jackson.databind.node.MissingNode.getInstance());
        var kinds=new TreeSet<String>();
        for(var d:data.path("acceptedDependencies"))kinds.add(change(d,com.fasterxml.jackson.databind.node.MissingNode.getInstance()));
        kinds.remove("DOCUMENT");
        return kinds.isEmpty()?"DOCUMENT":kinds.size()==1?kinds.first():"MIXED";
    }
    static Map<String,String> floors(JsonNode node){
        if(node.isMissingNode())return Map.of();
        require(node.isObject());
        var result=new TreeMap<String,String>();
        node.fields().forEachRemaining(e->{
            var parts=e.getKey().split("/",-1);
            require(parts.length==2&&STAGES.contains(parts[0])&&CHANGES.contains(parts[1])
                &&Set.of("HIGH","MEDIUM").contains(e.getValue().asText()));
            result.put(e.getKey(),e.getValue().asText());
        });
        return Map.copyOf(result);
    }
    static Facts classify(Facts facts,Map<String,String> floors){
        String floor=floors.get(facts.stage()+"/"+facts.change());
        if(floor==null||facts.risk().equals("HIGH")||floor.equals(facts.risk()))return facts;
        return new Facts(facts.stage(),floor,facts.change(),facts.phase());
    }
    static DeliveryPlan.Plan enforce(DeliveryPlan.Plan p,Facts facts){
        if(p.risk().equals(facts.risk())||"HIGH".equals(p.risk())||"STANDARD".equals(facts.risk()))return p;
        var reasons=new TreeSet<>(p.reasons());reasons.add("RISK_FLOOR");
        return new DeliveryPlan.Plan(p.mode(),facts.risk(),Collections.unmodifiableSet(reasons),p.lens(),p.matrixSha256(),p.obligations(),p.practiceVersion());
    }
    static Choice decide(TeamPractice.Revision revision,Facts facts){
        return decide(revision.version(),revision.document().decisions(),classify(facts,revision.document().riskFloors()),"NONE",revision.document().hitPolicy());
    }
    static Choice decide(int version,List<Row> rows,Facts facts){
        return decide(version,rows,facts,"NONE");
    }
    static Choice decide(int version,List<Row> rows,Facts facts,String method){
        return decide(version,rows,facts,method,"FIRST");
    }
    private static Row resolve(List<Row> rows,Facts facts,String policy,List<String> hits){
        Row result=null;
        for(var r:rows)if(match(r,facts)){
            hits.add(r.id());
            if(result==null)result=r;
            else switch(policy){
                case "UNIQUE"->throw ApiError.invalid("bpmn-decision-conflict");
                case "PRIORITY"->{
                    if(priority(r)<priority(result))result=r;
                    else if(priority(r)==priority(result)&&!r.method().equals(result.method()))throw ApiError.invalid("bpmn-decision-conflict");
                }
                case "COLLECT"->result=collect(result,r);
                default->throw ApiError.invalid("bpmn-decision-invalid");
            }
            if("FIRST".equals(policy))break;
        }
        if(result!=null&&result.check().endsWith("_GATE"))require(result.review().equals("AUTO"));
        return result==null?DEFAULT:result;
    }
    static Choice decide(int version,List<Row> rows,Facts facts,String method,String policy){
        return decide(version,rows,facts,method,policy,Workflow.hash("SDD-"+policy+"-1|"+rows));
    }
    private static Choice decide(int version,List<Row> rows,Facts facts,String method,String policy,String digest){
        var hits=new ArrayList<String>();
        Row rule=resolve(rows,facts,policy(policy),hits);
        if(!"NONE".equals(method)){
            require("CREATE".equals(facts.phase())&&facts.stage().equals(METHODS.get(method)));
            rule=new Row(rule.id(),rule.stage(),rule.risk(),rule.change(),rule.phase(),rule.generation(),rule.review(),rule.reuse(),rule.check(),method);
        }
        var controls=new ArrayList<>(List.of("SCHEMA","GRAPH"));
        switch(facts.stage()){
            case "architecture-model"->controls.add("ARCH_MODEL");
            case "api"->controls.add("OPENAPI");
            case "code","automated-tests"->controls.addAll(List.of("JAVA_IF_PRESENT","TEST_LINKS"));
            case "deployment"->controls.add("SHELL_IF_PRESENT");
            case "quality-review","release-review","developer-review","pr-review","architecture-review"->controls.add("EVIDENCE");
        }
        if(rule.check().equals("AUDIT"))controls.addAll(DecisionChecks.AUDIT);
        else if(!rule.check().equals("BASE"))controls.add(rule.check());
        var steps=new ArrayList<String>();
        steps.add("INPUT");
        if(!rule.method().equals("NONE"))steps.add("BMAD_"+rule.method());
        if(facts.phase().equals("REVIEW")){
            if("SAFE".equals(rule.reuse()))steps.add("REUSE_IF_BOUND");
            steps.add("REVIEW");
        }else{
            if(rule.generation().equals("AUTO")){
                if(facts.phase().equals("REWORK"))steps.add("NORMALIZE_IF_SAFE");
                else switch(facts.stage()){
                    case "automated-tests"->steps.add("COMPILE_TESTS");
                    case "contract-tests"->steps.add("CONTRACT_MATRIX");
                    case "quality-review"->steps.add("EVIDENCE");
                }
            }
            steps.add(facts.phase().equals("CREATE")?"AUTHOR_IF_NEEDED":"PATCH_IF_NEEDED");
        }
        steps.add("VERIFY");
        return new Choice(version,digest,facts,rule,List.copyOf(controls),List.copyOf(steps),policy,List.copyOf(hits));
    }
    public record Difference(Facts input,String previous,String candidate,List<String> removed,List<String> added,
                             String riskBefore,String riskAfter,String modelBefore,String modelAfter,
                             String methodBefore,String methodAfter,String reviewerBefore,String reviewerAfter,
                             String authorBefore,String authorAfter,String reuseBefore,String reuseAfter){}
    public record Comparison(int combinations,int defaults,List<String> unreachable,List<Difference> changes){}
    private static TeamPractice.Document table(JsonNode input){
        require(input.isObject());
        var copy=(ObjectNode)input.deepCopy();
        Input.only(copy,"decisions","hitPolicy","riskFloors","riskModels","benchmarks");
        copy.putObject("roles");copy.putObject("instructions");copy.putArray("skills");copy.putArray("disabled");
        copy.put("rules","");
        return TeamPractice.parse(copy);
    }
    private static Choice preview(TeamPractice.Document table,Facts facts){
        return decide(0,table.decisions(),classify(facts,table.riskFloors()),"NONE",table.hitPolicy(),"");
    }
    private static String source(TeamPractice.Document table,Facts facts){
        String key=facts.stage()+"/"+facts.risk();
        var trial=table.benchmarks().get(key);
        if(trial!=null)return "По замерам · "+trial.choose(null,false).source()+" · "+trial.suite().substring(0,12);
        return table.riskModels().getOrDefault(key,"AUTO");
    }
    static Comparison compare(ObjectNode input){
        Input.only(input,"before","after");
        var before=table(input.path("before"));
        var after=table(input.path("after"));
        var changes=new ArrayList<Difference>();
        var missing=new TreeSet<String>();
        after.decisions().forEach(r->missing.add(r.id()));
        int total=0,defaults=0;
        for(var stage:new TreeSet<>(STAGES))for(var phase:new TreeSet<>(PHASES))
            for(var risk:new TreeSet<>(RISKS))for(var change:new TreeSet<>(CHANGES)){
                var f=new Facts(stage,risk,change,phase);
                var a=preview(before,f);
                var z=preview(after,f);
                total++;
                if(z.matches().isEmpty())defaults++;
                missing.removeAll(z.matches());
                String from=source(before,a.facts()),to=source(after,z.facts());
                var x=a.rule();var y=z.rule();
                if(x.id().equals(y.id())&&a.facts().equals(z.facts())&&a.controls().equals(z.controls())&&
                    x.method().equals(y.method())&&x.generation().equals(y.generation())&&x.review().equals(y.review())&&
                    x.reuse().equals(y.reuse())&&from.equals(to)&&Objects.equals(
                        before.benchmarks().get(stage+"/"+a.facts().risk()),after.benchmarks().get(stage+"/"+z.facts().risk())))continue;
                changes.add(new Difference(f,x.id(),y.id(),a.controls().stream().filter(c->!z.controls().contains(c)).toList(),
                    z.controls().stream().filter(c->!a.controls().contains(c)).toList(),a.facts().risk(),z.facts().risk(),
                    from,to,x.method(),y.method(),x.review(),y.review(),x.generation(),y.generation(),x.reuse(),y.reuse()));
            }
        return new Comparison(total,defaults,List.copyOf(missing),List.copyOf(changes));
    }

    public static List<Choice> simulate(JsonNode body){
        require(body.isObject());
        Input.only((ObjectNode)body,"decisions","version","cases","hitPolicy","riskFloors");
        var floors=floors(body.path("riskFloors"));
        int version=Input.integer(body,"version",-1,0,Integer.MAX_VALUE);
        String policy=policy(body.has("hitPolicy")?Input.text(body,"hitPolicy",16):"FIRST");
        var rows=parse(body.path("decisions"),policy);
        var cases=body.path("cases");
        require(cases.isArray()&&!cases.isEmpty()&&cases.size()<=128);
        var result=new ArrayList<Choice>();
        for(var n:cases){
            require(n.isObject());Input.only((ObjectNode)n,"stage","risk","change","phase","method");
            result.add(decide(version,rows,classify(facts(n,false),floors),n.has("method")?Input.text(n,"method",24):"NONE",policy));
        }
        return List.copyOf(result);
    }
}
