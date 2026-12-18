package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import javax.lang.model.SourceVersion;
import org.sdd.common.ApiError;

/** Typed data only. Methods and classes are identifiers, never Java fragments. */
final class UnitCases {
    private UnitCases(){}
    static final String GUIDE="""
        Для простого публичного метода без зависимостей вместо source допустимы facts={unitTest,scenario,method,cases}.
        cases=[[ID сценария,[аргументы],ожидаемое значение]], до 20 строк, первая с ID scenario.
        Только строки, int, boolean, конструктор без параметров, тест в том же пакете. Для остальных случаев нужен обычный source.
        """;

    private static String identifier(String name){
        FactIssue.require(SourceVersion.isIdentifier(name)&&!SourceVersion.isKeyword(name)&&name.matches("[A-Za-z][A-Za-z0-9_]*"),"identifier");
        return name;
    }
    private static String literal(JsonNode v){
        FactIssue.require(v.isTextual()||v.isInt()||v.isBoolean(),"literal");
        if(v.isTextual())FactIssue.require(v.asText().length()<=200&&v.asText().chars().noneMatch(Character::isISOControl),"literal");
        return v.toString();
    }
    static void expand(ObjectNode node){
        if(!"IMPLEMENTATION".equals(node.path("kind").asText())||!node.path("facts").has("cases"))return;
        var f=(ObjectNode)node.get("facts");
        // By contract the first case carries the primary scenario. Never overwrite a conflict.
        if(!f.has("scenario")&&f.at("/cases/0/0").isTextual())f.set("scenario",f.at("/cases/0/0"));
        String path=node.path("file").asText(),test=f.path("unitTest").asText();
        FactIssue.require(path.matches("src/main/java/([a-zA-Z][a-zA-Z0-9_]*/)*[A-Za-z][a-zA-Z0-9_]*[.]java"),"file");
        String folder=path.substring("src/main/java/".length(),path.lastIndexOf('/')+1);
        FactIssue.require(test.startsWith("src/test/java/"+folder)&&test.lastIndexOf('/')=="src/test/java/".length()+folder.length()-1&&test.endsWith("Test.java"),"package");
        String type=identifier(DeveloperTests.target(path)),name=identifier(DeveloperTests.target(test));
        FactIssue.require(f.size()==4&&f.has("scenario")&&f.path("method").isTextual(),"cases");
        String method=identifier(f.remove("method").asText());
        var cases=f.remove("cases");
        FactIssue.require(cases.isArray()&&!cases.isEmpty()&&cases.size()<=20&&cases.at("/0/0").equals(f.path("scenario")),"cases");
        var code=new StringBuilder();
        if(!folder.isEmpty())code.append("package ").append(folder.substring(0,folder.length()-1).replace('/','.')).append(";\n");
        code.append("import org.junit.jupiter.api.Test;\nimport static org.junit.jupiter.api.Assertions.assertEquals;\n")
            .append("/** Examples from the accepted plan. */\nclass ").append(name).append(" {\n");
        for(var row:cases){
            FactIssue.require(row.isArray()&&row.size()==3&&row.path(0).asText().matches("SCN_[A-Z0-9_]{1,60}")&&row.path(1).isArray()&&row.path(1).size()<=12,"row");
            var args=new StringJoiner(", ");
            for(var value:row.get(1))args.add(literal(value));
            code.append("    /** ").append(row.get(0).asText()).append(" */\n    @Test\n    void ").append(row.get(0).asText())
                .append("() {\n        assertEquals(").append(literal(row.get(2))).append(", new ").append(type).append("().")
                .append(method).append("(").append(args).append("));\n    }\n");
        }
        f.put("source",code.append("}\n").toString());
    }
}
