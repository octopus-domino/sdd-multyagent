package org.sdd.orchestrator.bpmn;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

/** Build and run the actual emitted fixtures. Never pass user-provided source to these tests. */
class GeneratedModelTest {
    @TempDir Path temp;
    private String write(String language,String kind,String body)throws Exception{
        var program=ModelProgram.compile(kind,body);
        var files=ModelSources.generate(program,"note:"+kind,Workflow.hash(body),language);
        for(var file:files.entrySet())Files.writeString(temp.resolve(file.getKey()),file.getValue());
        return files.keySet().stream().filter(k->k.endsWith("Test.java")||k.endsWith(".test.mjs")).findFirst().orElseThrow();
    }
    private int invoke(String... args)throws Exception{
        var process=new ProcessBuilder(args).directory(temp.toFile()).redirectErrorStream(true)
            .redirectOutput(temp.resolve("output.txt").toFile()).start();
        try{assertTrue(process.waitFor(30,TimeUnit.SECONDS));return process.exitValue();}
        finally{process.destroyForcibly();}
    }
    private void mutate(String name)throws Exception{
        var file=temp.resolve(name);
        String code=Files.readString(file);
        assertTrue(code.contains("E01"));
        Files.writeString(file,code.replace("E01","MUTANT"));
    }
    private void compile(String test){
        var compiler=ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        assertEquals(0,compiler.run(null,null,null,"-encoding","UTF-8","-proc:none",
            temp.resolve(test.replace("Test.java",".java")).toString(),temp.resolve(test).toString()));
    }
    private static String escaped(){
        return ProductModelTest.TABLE.replace("OK","Кавычки\\\" и путь \\\\u000a </script>");
    }
    @Test void javaCodeAndMutation()throws Exception{
        String java=Path.of(System.getProperty("java.home"),"bin","java").toString();
        String test=write("java","MACHINE",ProductModelTest.MACHINE);
        compile(test);
        assertEquals(0,invoke(java,"-cp",".",test.replace(".java","")));
        test=write("java","TABLE",escaped());
        compile(test);
        assertEquals(0,invoke(java,"-cp",".",test.replace(".java","")));
        mutate(test.replace("Test.java",".java"));
        compile(test);
        assertNotEquals(0,invoke(java,"-cp",".",test.replace(".java","")));
    }
    @Test @EnabledIfEnvironmentVariable(named="SDD_MODEL_NODE",matches=".+")
    void javascriptCodeAndMutation()throws Exception{
        String node=System.getenv("SDD_MODEL_NODE");
        assertEquals(0,invoke(node,"--test",write("javascript","MACHINE",ProductModelTest.MACHINE)));
        String test=write("javascript","TABLE",escaped());
        assertEquals(0,invoke(node,"--test",test));
        mutate(test.replace(".test.mjs",".mjs"));
        assertNotEquals(0,invoke(node,"--test",test));
    }
}
