package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.*;
import org.sdd.orchestrator.Workflow;

/** Compile the explicit comparison as a precondition. Values outside it receive the declared error. */
final class BoundaryChecks {
    private BoundaryChecks(){}
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final Map<String,String> OPS=Map.of("EQ","==","NE","!=","GT",">","GE",">=","LT","<","LE","<=");
    static Map<String,String> generate(String id,JsonNode fact){
        String value=fact.path("value").asText(),op=fact.path("operator").asText(),code=fact.path("error").asText();
        if(!value.matches("-?(0|[1-9][0-9]{0,20})([.][0-9]{1,12})?")||!OPS.containsKey(op)||!code.matches("[A-Za-z][A-Za-z0-9_]{0,47}"))
            return Map.of();
        var threshold=new BigDecimal(value);
        String name="Bound"+Workflow.hash(id).substring(0,16);
        String java="""
            public final class %s {
              private %s() {}
              public static String check(java.math.BigDecimal value) {
                return value.compareTo(new java.math.BigDecimal("%s")) %s 0 ? null : "%s";
              }
            }
            """.formatted(name,name,value,OPS.get(op),code);
        var cases=JSON.createArrayNode();
        var test=new StringBuilder("public class "+name+"Test {\n  public static void main(String[] args) {\n");
        for(int side=-1;side<=1;side++){
            var x=threshold.add(threshold.ulp().multiply(BigDecimal.valueOf(side)));
            boolean pass=switch(op){
                case "EQ"->side==0;case "NE"->side!=0;case "GT"->side>0;case "GE"->side>=0;
                case "LT"->side<0;case "LE"->side<=0;default->throw new IllegalArgumentException();
            };
            cases.addObject().put("field",fact.path("field").asText()).put("value",x.toPlainString()).put("error",pass?null:code);
            test.append("    if (!java.util.Objects.equals(").append(pass?"null":"\""+code+"\"").append(", ")
                .append(name).append(".check(new java.math.BigDecimal(\"").append(x.toPlainString())
                .append("\")))) throw new AssertionError(\"").append(x.toPlainString()).append("\");\n");
        }
        return Map.of(name+".java",java,name+"Test.java",test.append("  }\n}\n").toString(),name+".cases.json",cases.toPrettyString());
    }
}
