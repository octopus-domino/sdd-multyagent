package org.sdd.orchestrator.bpmn;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.sdd.common.ApiError;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

/** Draft storage only, never passes untrusted XML into Flowable. */
public final class AuthoringXml {
    private AuthoringXml() {}
    public static String check(String xml){
        if(xml==null||xml.isBlank()||xml.getBytes(StandardCharsets.UTF_8).length>240000)
            throw ApiError.invalid("bpmn-draft-size");
        try{
            var factory=DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);factory.setXIncludeAware(false);factory.setExpandEntityReferences(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            var parser=factory.newDocumentBuilder();parser.setErrorHandler(new DefaultHandler());
            var doc=parser.parse(new InputSource(new StringReader(xml)));
            var root=doc.getDocumentElement();
            String ns=DraftProcessCompiler.BPMN;
            if(!ns.equals(root.getNamespaceURI())||!"definitions".equals(root.getLocalName()))throw new IllegalArgumentException();
            var processes=doc.getElementsByTagNameNS(ns,"process");
            if(processes.getLength()==0||processes.getLength()>20)throw new IllegalArgumentException();
            for(int i=0;i<processes.getLength();i++)if(!"false".equals(((Element)processes.item(i)).getAttribute("isExecutable")))
                throw new IllegalArgumentException();
            return xml;
        }catch(Exception invalid){throw ApiError.invalid("bpmn-draft-invalid");}
    }
}
