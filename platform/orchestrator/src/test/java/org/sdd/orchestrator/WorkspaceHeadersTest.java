package org.sdd.orchestrator;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise Tomcat's lifecycle validation, which MockMvc and direct filter calls skip. */
class WorkspaceHeadersTest {
    @Test void embeddedContainerStartsAndServesFilteredRequests(@TempDir Path temp) throws Exception {
        var tomcat=new Tomcat();
        tomcat.setBaseDir(temp.toString());
        tomcat.setPort(0);
        var connector=tomcat.getConnector();
        connector.setProperty("address","127.0.0.1");
        var context=tomcat.addContext("",temp.toString());
        var filter=new WorkspaceHeaders();
        filter.afterPropertiesSet();
        var def=new FilterDef();
        def.setFilterName("workspaceHeaders");
        def.setFilterClass(WorkspaceHeaders.class.getName());
        def.setFilter(filter);
        context.addFilterDef(def);
        var mapping=new FilterMap();
        mapping.setFilterName(def.getFilterName());
        mapping.addURLPattern("/*");
        context.addFilterMap(mapping);
        Tomcat.addServlet(context,"probe",new jakarta.servlet.http.HttpServlet(){
            @Override protected void doGet(jakarta.servlet.http.HttpServletRequest req,
                    jakarta.servlet.http.HttpServletResponse res){res.setStatus(204);}
        });
        context.addServletMappingDecoded("/v1/probe","probe");
        try{
            tomcat.start();
            assertTrue(context.getState().isAvailable());
            try(var client=HttpClient.newHttpClient()){
                var url=URI.create("http://127.0.0.1:"+connector.getLocalPort()+"/v1/probe");
                var reply=client.send(HttpRequest.newBuilder(url).build(),HttpResponse.BodyHandlers.discarding());
                assertEquals(204,reply.statusCode());
                assertEquals("no-store",reply.headers().firstValue("Cache-Control").orElseThrow());
                assertEquals("DENY",reply.headers().firstValue("X-Frame-Options").orElseThrow());
                var policy=reply.headers().firstValue("Content-Security-Policy").orElseThrow();
                assertTrue(policy.contains("frame-ancestors 'none'"));
                if(System.getProperty("sdd.drawio.path","").isBlank()){
                    assertTrue(policy.contains("frame-src 'none'"));
                }else if(Boolean.getBoolean("sdd.test.expectDrawio")){
                    assertTrue(policy.contains("frame-src "+DiagramAssets.ORIGIN+";"));
                    var editor=HttpRequest.newBuilder(URI.create(DiagramAssets.ORIGIN+"/")).build();
                    assertEquals(200,client.send(editor,HttpResponse.BodyHandlers.discarding()).statusCode());
                }else assertTrue(policy.contains("frame-src 'none'")||policy.contains("frame-src "+DiagramAssets.ORIGIN+";"));
            }
        }finally{
            try{tomcat.stop();}finally{tomcat.destroy();filter.destroy();}
        }
    }
}
