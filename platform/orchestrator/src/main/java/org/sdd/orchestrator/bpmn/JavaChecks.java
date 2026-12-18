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
        final Set<String> mvcResults=new HashSet<>(),controllers=new HashSet<>(),mvcFields=new HashSet<>();
        final boolean mvc;
        boolean checked;
        Flow(String target,boolean mvc){this.target=target;this.mvc=mvc;}
        private static String local(Tree ref){
            String name=ref.toString();
            return name.startsWith("this.")?name.substring(5):name;
        }
        // Only a perform on a bound MockMvc, or its still-live ResultActions, proves an MVC assertion.
        boolean mvcResult(Tree ref){
            if(ref==null)return false;
            if(ref instanceof ParenthesizedTree p)return mvcResult(p.getExpression());
            if(!(ref instanceof MethodInvocationTree c))return mvcResults.contains(local(ref));
            if(!(c.getMethodSelect() instanceof MemberSelectTree sel))return false;
            return switch(method(c)){
                case "perform"->mvcFields.contains(local(sel.getExpression()))||builder(sel.getExpression());
                case "andDo","andExpect","andExpectAll"->mvcResult(sel.getExpression());
                default->false;
            };
        }
        boolean builder(Tree ref){
            if(!(ref instanceof MethodInvocationTree c))return false;
            if(method(c).equals("standaloneSetup"))return c.getArguments().stream().anyMatch(a->
                a instanceof NewClassTree n&&targetType(n.getIdentifier().toString(),target)||controllers.contains(local(a)));
            return c.getMethodSelect() instanceof MemberSelectTree sel&&builder(sel.getExpression());
        }
        boolean actual(Tree expression){
            if(expression==null)return false;
            var found=new boolean[1];
            new TreeScanner<Void,Void>(){
                @Override public Void visitIdentifier(IdentifierTree t,Void v){
                    if(values.contains(t.getName().toString()))found[0]=true;
                    return null;
                }
                @Override public Void visitMemberReference(MemberReferenceTree ref,Void v){
                    String owner=local(ref.getQualifierExpression());
                    if(receivers.contains(owner)||targetType(owner,target))found[0]=true;
                    return null;
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    if(t.getMethodSelect() instanceof MemberSelectTree select){
                        String receiver=local(select.getExpression());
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
            receivers.remove(name);values.remove(name);controllers.remove(name);mvcResults.remove(name);mvcFields.remove(name);
            if(targetType(type,target)||t.getInitializer() instanceof NewClassTree c&&targetType(c.getIdentifier().toString(),target)){
                receivers.add(name);controllers.add(name);
            }
            if(mvc&&type.endsWith("MockMvc")||builder(t.getInitializer())){
                mvcFields.add(name);receivers.add(name);
            }
            if(mvcResult(t.getInitializer()))mvcResults.add(name);
            if(actual(t.getInitializer()))values.add(name);
        }
        @Override public Void visitVariable(VariableTree t,Void v){variable(t);return super.visitVariable(t,v);}
        @Override public Void visitAssignment(AssignmentTree t,Void v){
            String name=local(t.getVariable());
            if(mvcResult(t.getExpression()))mvcResults.add(name);else mvcResults.remove(name);
            if(builder(t.getExpression())){mvcFields.add(name);receivers.add(name);}
            else if(mvcFields.remove(name))receivers.remove(name);
            if(actual(t.getExpression()))values.add(name);else values.remove(name);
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
            if("assertAll".equals(name)){
                for(var arg:args)if(arg instanceof LambdaExpressionTree lambda)scan(lambda.getBody(),v);
                return super.visitMethodInvocation(call,v);
            }
            if(ASSERTIONS.contains(name)||FLUENT.contains(name)&&call.getMethodSelect().toString().contains("assertThat(")){
                boolean ok=false;
                if(name.startsWith("andExpect")){
                    ok=!args.isEmpty()&&call.getMethodSelect() instanceof MemberSelectTree sel&&mvcResult(sel.getExpression());
                    FactIssue.require(ok,"mvc");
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
                .anyMatch(a->a.getAnnotationType().toString().endsWith("WebMvcTest")&&
                    java.util.regex.Pattern.compile("(?<![A-Za-z0-9_$])"+java.util.regex.Pattern.quote(target)+"[.]class").matcher(a.toString()).find());
            for(var member:type.getMembers()){
                if(!(member instanceof MethodTree m)||!annotation(m.getModifiers(),"Test"))continue;
                FactIssue.require(m.getBody()!=null&&m.getReturnType()!=null&&!annotation(m.getModifiers(),"Disabled")&&"void".equals(m.getReturnType().toString())
                    &&Collections.disjoint(m.getModifiers().getFlags(),Set.of(javax.lang.model.element.Modifier.PRIVATE,javax.lang.model.element.Modifier.STATIC)),"method");
                var flow=new Flow(target,mvc);
                for(var field:type.getMembers())if(field instanceof VariableTree f)flow.variable(f);
                // Only a setup assignment can bind an MVC field. Never credit assertions made in setup.
                for(var memberSetup:type.getMembers())if(memberSetup instanceof MethodTree setup
                    &&annotation(setup.getModifiers(),"BeforeEach")&&setup.getBody()!=null){
                    for(var stmt:setup.getBody().getStatements())if(stmt instanceof ExpressionStatementTree exp
                        &&exp.getExpression() instanceof AssignmentTree assign&&flow.builder(assign.getExpression())){
                        String field=Flow.local(assign.getVariable());
                        flow.mvcFields.add(field);flow.receivers.add(field);
                    }
                }
                for(var param:m.getParameters())flow.variable(param);
                flow.scan(m.getBody(),null);
                FactIssue.require(flow.checked,"noassert");
                FactIssue.require(methods.add(m.getName().toString()),"duplicate");
            }
        }
        FactIssue.require(found,"class");
        FactIssue.require(!methods.isEmpty(),"test");
        return methods;
    }
}
