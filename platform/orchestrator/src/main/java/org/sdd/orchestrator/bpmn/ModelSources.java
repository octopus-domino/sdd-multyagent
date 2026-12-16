package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.node.TextNode;
import java.util.*;
import java.util.stream.Collectors;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;

/** Identifiers are derived from digests. Model values occur only as encoded string literals. */
final class ModelSources {
    private ModelSources(){}
    private static String quote(String text){
        return TextNode.valueOf(text).toString().replace("<","\\u003c").replace(">","\\u003e")
            .replace("\u2028","\\u2028").replace("\u2029","\\u2029");
    }
    private static String args(List<String> parts){
        return parts.stream().map(ModelSources::quote).collect(Collectors.joining(", "));
    }
    static Map<String,String> generate(ModelProgram p,String key,String sha,String language){
        String name="Rule"+Workflow.hash(key).substring(0,16);
        String header="// SDD Model v1 | SHA-256 "+sha+"\n";
        return switch(language){
            case "java"->java(p,name,header);
            case "javascript"->javascript(p,name,header);
            default->throw ApiError.invalid("model-language");
        };
    }
    private static Map<String,String> javascript(ModelProgram p,String name,String header){
        var code=new StringBuilder(header).append("export const fields = Object.freeze([").append(args(p.fields())).append("]);\n");
        if(p.initial()!=null)code.append("export const initial = ").append(quote(p.initial())).append(";\n");
        code.append("const outputs = new Map([\n");
        for(var c:p.rows())code.append("  [JSON.stringify([").append(args(c.input())).append("]), ").append(quote(c.output())).append("],\n");
        code.append("""
            ]);
            export function evaluate(...values) {
              if (values.every(x => typeof x === 'string')) {
                const key = JSON.stringify(values);
                if (outputs.has(key)) return outputs.get(key);
              }
              throw new RangeError('Outside model domain');
            }
            """);
        var tests=new StringBuilder(header).append("import { test } from 'node:test';\nimport assert from 'node:assert/strict';\n")
            .append("import { evaluate } from './").append(name).append(".mjs';\n");
        for(boolean independent:List.of(false,true)){
            String title=independent?"example":"row";
            int i=0;
            for(var c:independent?p.examples():p.rows())
                tests.append("test('").append(title).append(" ").append(++i).append("', () => assert.equal(evaluate(")
                    .append(args(c.input())).append("), ").append(quote(c.output())).append("));\n");
        }
        tests.append("test('outside domain', () => assert.throws(() => evaluate(), RangeError));\n");
        return Map.of(name+".mjs",code.toString(),name+".test.mjs",tests.toString());
    }
    private static Map<String,String> java(ModelProgram p,String name,String header){
        var code=new StringBuilder(header).append("import java.util.*;\n\npublic final class ").append(name).append(" {\n")
            .append("    private ").append(name).append("() {}\n")
            .append("    public static final List<String> FIELDS = List.of(").append(args(p.fields())).append(");\n");
        if(p.initial()!=null)code.append("    public static final String INITIAL = ").append(quote(p.initial())).append(";\n");
        code.append("""
                private static final Map<List<String>, String> OUTPUTS = build();

                public static String evaluate(String... values) {
                    if (values != null && Arrays.stream(values).allMatch(Objects::nonNull)) {
                        String result = OUTPUTS.get(List.of(values));
                        if (result != null) return result;
                    }
                    throw new IllegalArgumentException("Outside model domain");
                }

                private static Map<List<String>, String> build() {
                    var data = new HashMap<List<String>, String>();
            """);
        var tests=new StringBuilder(header).append("public final class ").append(name).append("Test {\n")
            .append("    public static void main(String[] args) {\n");
        var groups=new StringBuilder();
        var checks=new StringBuilder();
        // Keep bytecode methods small even for tables at the upper bound.
        int number=0;
        for(boolean independent:List.of(false,true)){
            var cases=independent?p.examples():p.rows();
            for(int start=0;start<cases.size();start+=48){
                int group=++number;
                if(!independent){
                    code.append("        fill").append(group).append("(data);\n");
                    groups.append("    private static void fill").append(group).append("(Map<List<String>, String> data) {\n");
                }
                tests.append("        check").append(group).append("();\n");
                checks.append("    private static void check").append(group).append("() {\n");
                for(int i=start;i<Math.min(start+48,cases.size());i++){
                    var row=cases.get(i);
                    String values=args(row.input()),out=quote(row.output());
                    if(!independent)groups.append("        data.put(List.of(").append(values).append("), ").append(out).append(");\n");
                    checks.append("        if (!").append(out).append(".equals(").append(name).append(".evaluate(")
                        .append(values).append("))) throw new AssertionError(\"").append(independent?"example ":"row ").append(i+1).append("\");\n");
                }
                if(!independent)groups.append("    }\n");
                checks.append("    }\n");
            }
        }
        code.append("        return Map.copyOf(data);\n    }\n").append(groups).append("}\n");
        tests.append("        try {\n            ").append(name).append(".evaluate();\n            throw new AssertionError(\"outside domain\");\n")
            .append("        } catch (IllegalArgumentException expected) { /* rejected */ }\n    }\n").append(checks).append("}\n");
        return Map.of(name+".java",code.toString(),name+"Test.java",tests.toString());
    }
}
