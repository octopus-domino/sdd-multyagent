package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;

class DiagramDocumentTest {
    private void check(String kind,String xml)throws IOException{
        var buf=new ByteArrayOutputStream();
        try(var stream=new GZIPOutputStream(buf)){stream.write(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        DiagramDocument.validate(new ObjectMapper().createObjectNode().put("share",false)
            .put("body","SDD-DIAGRAM/1 "+kind+"\n"+Base64.getEncoder().encodeToString(buf.toByteArray())));
    }
    @Test void boundedInertDocuments()throws IOException{
        String doc="<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'><process isExecutable='false'/></definitions>";
        check("BPMN",doc);
        check("ER","<mxGraphModel/>");
        check("C4","<mxfile/>");
        assertThrows(ApiError.class,()->check("BPMN",doc.replace("false","true")));
        assertThrows(ApiError.class,()->check("C4",doc));
        assertThrows(ApiError.class,()->check("C4","<!DOCTYPE mxfile><mxfile/>"));
        assertThrows(ApiError.class,()->check("ER","<mxfile>"+"a".repeat(240001)+"</mxfile>"));
    }
}
