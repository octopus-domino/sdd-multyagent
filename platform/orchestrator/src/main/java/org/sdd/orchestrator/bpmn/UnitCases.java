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
    private static void valid(boolean ok){if(!ok)throw ApiError.invalid("bpmn-assembly-object-facts");}
    private static String identifier(String name){
        valid(SourceVersion.isIdentifier(name)&&!SourceVersion.isKeyword(name)&&name.matches("[A-Za-z][A-Za-z0-9_]*"));
        return name;
    }
    private static String literal(JsonNode v){
        valid(v.isTextual()||v.isInt()||v.isBoolean());
        if(v.isTextual())valid(v.asText().length()<=200&&v.asText().chars().noneMatch(Character::isISOControl));
        return v.toString();
    }
    static void expand(ObjectNode node){
        if(!"IMPLEMENTATION".equals(node.path("kind").asText())||!node.path("facts").has("cases"))return;
        var f=(ObjectNode)node.get("facts");
        String path=node.path("file").asText(),test=f.path("unitTest").asText();
        valid(path.matches("src/main/java/([a-zA-Z][a-zA-Z0-9_]*/)*[A-Za-z][a-zA-Z0-9_]*[.]java"));
        String folder=path.substring("src/main/java/".length(),path.lastIndexOf('/')+1);
        valid(test.startsWith("src/test/java/"+folder)&&test.lastIndexOf('/')=="src/test/java/".length()+folder.length()-1&&test.endsWith("Test.java"));
        String type=identifier(DeveloperTests.target(path)),name=identifier(DeveloperTests.target(test));
        valid(f.size()==4&&f.has("scenario")&&f.path("method").isTextual());
        String method=identifier(f.remove("method").asText());
        var cases=f.remove("cases");
        valid(cases.isArray()&&!cases.isEmpty()&&cases.size()<=20&&cases.at("/0/0").equals(f.path("scenario")));
        var code=new StringBuilder();
        if(!folder.isEmpty())code.append("package ").append(folder.substring(0,folder.length()-1).replace('/','.')).append(";\n");
        code.append("import org.junit.jupiter.api.Test;\nimport static org.junit.jupiter.api.Assertions.assertEquals;\n")
            .append("/** Examples from the accepted plan. */\nclass ").append(name).append(" {\n");
        for(var row:cases){
            valid(row.isArray()&&row.size()==3&&row.path(0).asText().matches("SCN_[A-Z0-9_]{1,60}")&&row.path(1).isArray()&&row.path(1).size()<=12);
            var args=new StringJoiner(", ");
            for(var value:row.get(1))args.add(literal(value));
            code.append("    /** ").append(row.get(0).asText()).append(" */\n    @Test\n    void ").append(row.get(0).asText())
                .append("() {\n        assertEquals(").append(literal(row.get(2))).append(", new ").append(type).append("().")
                .append(method).append("(").append(args).append("));\n    }\n");
        }
        f.put("source",code.append("}\n").toString());
    }
}
