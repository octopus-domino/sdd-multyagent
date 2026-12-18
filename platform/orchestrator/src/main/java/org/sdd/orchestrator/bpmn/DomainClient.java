package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Emit a module with a closed operation table. No expressions are taken from model text. */
final class DomainClient {
    private DomainClient(){}
    static String module(List<JsonNode> operations,JsonNode schemas){
        var routes=new TreeMap<String,List<String>>();
        for(var op:operations){
            String path=op.path("path").asText();
            if(path.contains("//")||path.endsWith("/.")||path.contains("/./"))return null;
            routes.put(op.path("operation").asText(),List.of(op.path("method").asText(),path,
                op.path("request").asText(),op.path("response").asText(),op.path("status").asText(),op.path("access").asText()));
        }
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        return """
            // Generated from the approved product model. Integer values must be safe JS integers.
            const routes = new Map(%s);
            const schemas = %s;
            function check(type, value) {
              if (type === '-') {
                if (value !== undefined) throw new TypeError('Unexpected body');
                return;
              }
              if (!Object.hasOwn(schemas,type) || !value || typeof value !== 'object' || Array.isArray(value))
                throw new TypeError('Expected object');
              const schema = schemas[type];
              for (const key of schema.required ?? []) {
                if (!Object.hasOwn(value,key)) throw new TypeError('Missing field ' + key);
              }
              for (const [key,x] of Object.entries(value)) {
                if (!Object.hasOwn(schema.properties,key)) throw new TypeError('Unknown field ' + key);
                const kind = schema.properties[key].type;
                const ok = kind === 'integer' ? Number.isSafeInteger(x)
                  : kind === 'number' ? Number.isFinite(x) : typeof x === kind;
                if (!ok) throw new TypeError('Invalid field ' + key);
              }
            }
            export function client(origin, transport = globalThis.fetch) {
              const base = new URL(origin);
              if (!['https:', 'http:'].includes(base.protocol) || base.username || base.password ||
                  base.pathname !== '/' || base.search || base.hash) throw new TypeError('Expected HTTP origin');
              return async function call(operation, input, {token, signal} = {}) {
                if (!routes.has(operation)) throw new TypeError('Unknown operation');
                const [method,path,request,response,status,access] = routes.get(operation);
                const headers = {Accept:'application/json'};
                if (access === 'bearer') {
                  if (typeof token !== 'string' || !/^[A-Za-z0-9._~+/-]+=*$/.test(token)) throw new TypeError('Missing or invalid token');
                  headers.Authorization = 'Bearer ' + token;
                }
                check(request,input);
                const body = input === undefined ? undefined : JSON.stringify(input);
                if (body !== undefined) {
                  check(request,JSON.parse(body));
                  headers['Content-Type'] = 'application/json';
                }
                const res = await transport(new URL(path,base), {method,headers,body,signal,redirect:'error',credentials:'omit'});
                if (res.status !== Number(status)) throw Object.assign(new Error('Unexpected HTTP status'),{status:res.status});
                if (response === '-') return;
                if (res.headers.get('content-type')?.split(';')[0].trim().toLowerCase() !== 'application/json')
                  throw new TypeError('Expected application/json');
                const value = await res.json();
                check(response,value);
                return value;
              };
            }
            """.formatted(json.valueToTree(routes.entrySet().stream().map(e->List.of(e.getKey(),e.getValue())).toList()).toString(),schemas.toString());
    }
}
