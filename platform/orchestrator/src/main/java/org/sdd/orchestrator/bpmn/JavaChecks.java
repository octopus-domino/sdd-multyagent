package org.sdd.orchestrator.bpmn;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import java.net.URI;
import java.util.*;
import javax.tools.*;
import org.sdd.common.ApiError;


/** Parse only. No class loading, annotation processing, compilation or execution of proposed files. */
final class JavaChecks {
    private JavaChecks(){}
    private static final Set<String> ASSERTIONS=Set.of("assertEquals","assertNotEquals","assertArrayEquals",
        "assertTrue","assertFalse","assertNull","assertNotNull","assertSame","assertNotSame","assertThrows",
        "assertThrowsExactly","assertIterableEquals","assertInstanceOf","assertLinesMatch","andExpect","andExpectAll");
    private static final Set<String> FLUENT=Set.of("isEqualTo","isNotEqualTo","isEqualByComparingTo","isZero",
        "isTrue","isFalse","contains","containsExactly","isNull","isNotNull","isEmpty","isInstanceOf","hasMessage");
    private static List<ClassTree> parse(String source){
        var compiler=ToolProvider.getSystemJavaCompiler();
        if(compiler==null)throw ApiError.unavailable("bpmn-jdk-compiler-required");
        var input=new SimpleJavaFileObject(URI.create("string:///Draft.java"),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignore){return source;}
        };
        var errors=new DiagnosticCollector<JavaFileObject>();
        try(var manager=compiler.getStandardFileManager(errors,Locale.ROOT,null)){
            var task=(JavacTask)compiler.getTask(null,manager,errors,List.of("-proc:none"),null,List.of(input));
            var unit=task.parse().iterator().next();
            for(var d:errors.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR){
                long line=d.getLineNumber();
                throw FactIssue.error(line>0?"java-line-"+line:"java");
            }
            return unit.getTypeDecls().stream().filter(ClassTree.class::isInstance).map(ClassTree.class::cast).toList();
        }catch(java.io.IOException|StackOverflowError failure){throw FactIssue.error("java");}
    }
    static void inspect(String source,Map<String,Integer> findings){
        for(String line:source.split("\\R")){
            if(!line.stripTrailing().equals(line))findings.merge("TRAILING_SPACE",1,Integer::sum);
            if(line.length()>140)findings.merge("LONG_LINE",1,Integer::sum);
            if(line.startsWith("\t"))findings.merge("TAB_INDENT",1,Integer::sum);
        }
        var scanner=new TreeScanner<Void,Void>(){
            void hit(String name){findings.merge(name,1,Integer::sum);}
            @Override public Void visitCatch(CatchTree t,Void v){
                if(t.getBlock().getStatements().isEmpty())hit("EMPTY_CATCH");
                return super.visitCatch(t,v);
            }
            @Override public Void visitMethod(MethodTree t,Void v){
                if(t.getParameters().size()>7)hit("MANY_PARAMETERS");
                if(t.getBody()!=null&&t.getBody().getStatements().size()>30)hit("LONG_METHOD");
                return super.visitMethod(t,v);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                String target=t.getMethodSelect().toString();
                if(target.startsWith("System.out.")||target.startsWith("System.err.")||target.endsWith(".printStackTrace"))hit("CONSOLE");
                return super.visitMethodInvocation(t,v);
            }
        };
        for(var type:parse(source))scanner.scan(type,null);
    }
    static boolean executable(String source){
        for(var type:parse(source))for(var member:type.getMembers())
            if(member instanceof MethodTree m&&m.getBody()!=null&&m.getReturnType()!=null&&!m.getName().contentEquals("main"))return true;
        return false;
    }
    private static boolean annotation(ModifiersTree mods,String name){
        return mods.getAnnotations().stream().anyMatch(a->{
            String id=a.getAnnotationType().toString();
            return id.equals(name)||id.equals("org.junit.jupiter.api."+name);
        });
    }
    private static String method(MethodInvocationTree call){
        return call.getMethodSelect() instanceof MemberSelectTree m?m.getIdentifier().toString():call.getMethodSelect().toString();
    }
    private static boolean targetType(String name,String target){
        return target==null||name.equals(target)||name.endsWith("."+target);
    }
    private static final class Flow extends TreeScanner<Void,Void>{
        final String target;
        final Set<String> receivers=new HashSet<>(),values=new HashSet<>();
        boolean checked;
        Flow(String target){this.target=target;}
        boolean actual(Tree expression){
            if(expression==null)return false;
            var found=new boolean[1];
            new TreeScanner<Void,Void>(){
                @Override public Void visitIdentifier(IdentifierTree t,Void v){
                    if(values.contains(t.getName().toString()))found[0]=true;
                    return null;
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    if(t.getMethodSelect() instanceof MemberSelectTree select){
                        String receiver=select.getExpression().toString();
                        if((receivers.contains(receiver)||targetType(receiver,target))&&!method(t).startsWith("assert")
                            ||select.getExpression() instanceof NewClassTree c&&targetType(c.getIdentifier().toString(),target))
                            found[0]=true;
                    }
                    return super.visitMethodInvocation(t,v);
                }
            }.scan(expression,null);
            return found[0];
        }
        void variable(VariableTree t){
            String name=t.getName().toString();
            String type=Objects.toString(t.getType(),"");
            if(targetType(type,target)||t.getInitializer() instanceof NewClassTree c&&targetType(c.getIdentifier().toString(),target))
                receivers.add(name);
            if(actual(t.getInitializer()))values.add(name);
        }
        @Override public Void visitVariable(VariableTree t,Void v){variable(t);return super.visitVariable(t,v);}
        @Override public Void visitAssignment(AssignmentTree t,Void v){
            if(actual(t.getExpression()))values.add(t.getVariable().toString());else values.remove(t.getVariable().toString());
            return super.visitAssignment(t,v);
        }
        @Override public Void visitLambdaExpression(LambdaExpressionTree t,Void v){return null;}
        @Override public Void visitClass(ClassTree t,Void v){return null;}
        @Override public Void visitIf(IfTree t,Void v){
            if("false".equals(t.getCondition().toString().replace("(","").replace(")","")))return scan(t.getElseStatement(),v);
            return super.visitIf(t,v);
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree call,Void v){
            var args=call.getArguments();
            String name=method(call);
            if(ASSERTIONS.contains(name)||FLUENT.contains(name)&&call.getMethodSelect().toString().contains("assertThat(")){
                boolean ok=false;
                if(name.startsWith("andExpect")){
                    String chain=call.getMethodSelect().toString();
                    ok=chain.contains(".perform(")&&!args.isEmpty()&&receivers.contains(chain.substring(0,chain.indexOf(".perform(")));
                }else if(FLUENT.contains(name)){
                    ok=actual(call.getMethodSelect());
                }else if(Set.of("assertTrue","assertFalse","assertNull","assertNotNull").contains(name)){
                    ok=!args.isEmpty()&&actual(args.getFirst());
                }else if(args.size()>=2){
                    ok=!args.get(0).toString().equals(args.get(1).toString())&&(actual(args.get(0))||actual(args.get(1)));
                }
                FactIssue.require(ok,"assert");
                checked=true;
            }
            return super.visitMethodInvocation(call,v);
        }
    }
    // ModelFacts reads a signed node repeatedly. Cache successful parses only, never source or compiler objects.
    private record Key(String hash,String name,String target){}
    private static final Map<Key,Set<String>> validated=Collections.synchronizedMap(new LinkedHashMap<>(128,0.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<Key,Set<String>> e){return size()>128;}
    });
    static Set<String> tests(String source,String name,String target){
        var key=new Key(org.sdd.orchestrator.Workflow.hash(source),name,target);
        var hit=validated.get(key);
        if(hit!=null)return hit;
        var result=Set.copyOf(check(source,name,target));
        validated.put(key,result);
        return result;
    }
    private static Set<String> check(String source,String name,String target){
        var methods=new TreeSet<String>();
        boolean found=false;
        for(var type:parse(source)){
            if(!type.getSimpleName().contentEquals(name))continue;
            found=true;
            FactIssue.require(!annotation(type.getModifiers(),"Disabled")&&!type.getModifiers().getFlags().contains(javax.lang.model.element.Modifier.ABSTRACT),"disabled");
            boolean mvc=target==null||type.getModifiers().getAnnotations().stream()
                .anyMatch(a->a.getAnnotationType().toString().endsWith("WebMvcTest")&&a.toString().contains(target+".class"))
                ||type.toString().contains("standaloneSetup(new "+target+"(");
            for(var member:type.getMembers()){
                if(!(member instanceof MethodTree m)||!annotation(m.getModifiers(),"Test"))continue;
                FactIssue.require(m.getBody()!=null&&m.getReturnType()!=null&&!annotation(m.getModifiers(),"Disabled")&&"void".equals(m.getReturnType().toString())
                    &&Collections.disjoint(m.getModifiers().getFlags(),Set.of(javax.lang.model.element.Modifier.PRIVATE,javax.lang.model.element.Modifier.STATIC)),"method");
                var flow=new Flow(target);
                for(var field:type.getMembers())if(field instanceof VariableTree f){
                    flow.variable(f);
                    if(mvc&&f.getType().toString().endsWith("MockMvc"))flow.receivers.add(f.getName().toString());
                }
                flow.scan(m.getBody(),null);
                FactIssue.require(flow.checked,"assert");
                FactIssue.require(methods.add(m.getName().toString()),"duplicate");
            }
        }
        FactIssue.require(found,"class");
        FactIssue.require(!methods.isEmpty(),"test");
        return methods;
    }
}
