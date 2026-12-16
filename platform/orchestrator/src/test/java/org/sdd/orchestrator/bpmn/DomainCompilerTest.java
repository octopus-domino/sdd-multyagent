package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.nio.file.*;
import javax.tools.ToolProvider;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DomainCompilerTest {
    @TempDir Path temp;
    private static final ObjectMapper JSON=new ObjectMapper();
    private ObjectLedger.Entry item(String id,String kind,String body){
        return new ObjectLedger.Entry("product",1,"note:"+id,kind,"Title\nMODEL/1 "+body.strip(),"sha",List.of());
    }
    private List<ObjectLedger.Entry> model(){
        return List.of(item("A","DATA","""
            {"entity":"Account","field":"id","type":"integer","required":"true","key":"true"}
            """),item("B","DATA","""
            {"entity":"Account","field":"amount","type":"number","required":"false","key":"false"}
            """),item("C","API","""
            {"operation":"create","method":"POST","path":"/accounts","request":"Account","response":"Account",
            "access":"bearer","status":"201","description":"Create account"}
            """));
    }
    @Test void compileAndResolveMcp()throws Exception{
        var rows=model();
        var bundle=DomainCompiler.compile("head",rows);
        assertEquals(List.of(),bundle.warnings());
        var files=bundle.files();
        assertEquals(5,files.size());
        assertEquals(files,DomainCompiler.compile("head",rows.reversed()).files());
        var spec=JSON.readTree(files.get("openapi.json"));
        assertTrue(spec.at("/paths/~1accounts/post/security/0/bearerAuth").isArray());
        assertEquals("id",spec.at("/components/schemas/Account/required/0").asText());
        var java=temp.resolve("AccountDto.java");
        Files.writeString(java,files.get("AccountDto.java"));
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,"-proc:none",java.toString()));
        assertEquals(5,ModelContext.generated(rows,JSON.createObjectNode(),"code").size());
        assertEquals(1,ModelContext.generated(rows,JSON.createObjectNode(),"api").size());
        assertTrue(DomainCompiler.compile("x",List.of(rows.getLast())).files().isEmpty());
        assertTrue(DomainCompiler.compile("x",List.of(rows.getFirst(),rows.getFirst())).files().isEmpty());
        assertTrue(DomainCompiler.compile("x",List.of(item("X","DATA","{}"))).files().isEmpty());
    }
    @Test @EnabledIfEnvironmentVariable(named="SDD_MODEL_NODE",matches=".+")
    void checkGeneratedTests()throws Exception{
        var file=temp.resolve("data.test.mjs");
        String source=DomainCompiler.compile("h",model()).files().get("Account.contract.test.mjs");
        for(boolean mutate:List.of(false,true)){
            Files.writeString(file,mutate?source.replace("Number.isSafeInteger(v)","true"):source);
            var p=new ProcessBuilder(System.getenv("SDD_MODEL_NODE"),"--test",file.toString()).redirectErrorStream(true)
                .redirectOutput(temp.resolve("test.log").toFile()).start();
            assertTrue(p.waitFor(15,TimeUnit.SECONDS));
            assertEquals(!mutate,p.exitValue()==0);
        }
    }
    @Test @EnabledIfEnvironmentVariable(named="SDD_BPMN_TEST_JDBC",matches="jdbc:postgresql:.*")
    void executeAllStatementsInTemporarySchema()throws Exception{
        var files=DomainCompiler.compile("h",model()).files();
        try(var db=java.sql.DriverManager.getConnection(System.getenv("SDD_BPMN_TEST_JDBC"),System.getenv("SDD_BPMN_TEST_USER"),System.getenv("SDD_BPMN_TEST_PASSWORD"))){
            db.setAutoCommit(false);
            try(var sql=db.createStatement()){
                sql.execute("SET LOCAL search_path TO pg_temp");
                sql.execute(files.get("Account.sql"));
                var commands=JSON.readTree(files.get("Account.crud.json"));
                for(String op:List.of("create","update","read","delete")){
                    try(var stmt=db.prepareStatement(commands.get(op).asText())){
                        if(Set.of("create","update").contains(op)){stmt.setInt(1,op.equals("create")?2:4);stmt.setInt(2,1);}
                        else stmt.setInt(1,1);
                        if(op.equals("read")){
                            try(var rs=stmt.executeQuery()){assertTrue(rs.next());assertEquals(4,rs.getInt("amount"));}
                        }else assertEquals(1,stmt.executeUpdate());
                    }
                }
            }finally{db.rollback();}
        }
    }

    @Test void exactBoundaryAndExecutableExamples()throws Exception{
        var rows=List.of(item("bound","CONSTRAINT","""
            {"field":"amount","operator":"NE","value":"0.00","error":"DIV_ZERO"}
            """));
        var result=DomainCompiler.compile("head",rows);
        assertEquals(3,result.files().size());
        var src=new ArrayList<String>();String main="";
        for(var e:result.files().entrySet())if(e.getKey().endsWith(".java")){
            var path=temp.resolve(e.getKey());Files.writeString(path,e.getValue());src.add(path.toString());
            if(e.getKey().endsWith("Test.java"))main=e.getKey().replace(".java","");
        }else assertEquals("-0.01",JSON.readTree(e.getValue()).at("/0/value").asText());
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,src.toArray(String[]::new)));
        var p=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-cp",temp.toString(),main).start();
        assertTrue(p.waitFor(10,TimeUnit.SECONDS));assertEquals(0,p.exitValue());
    }
}
