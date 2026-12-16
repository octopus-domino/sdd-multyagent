package org.sdd.orchestrator;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.ZipFile;

/** Serve verified draw.io static files on a separate origin. Never deploy the WAR or start its servlets. */
final class DiagramAssets implements AutoCloseable {
    static final String HASH="cc6328e611ed6c5ccb9d8573ddbe07c5c3f0b4f6a37dde02eb01ff81e121ef98";
    static final String ORIGIN="http://127.0.0.1:5182";
    private static final String POLICY="default-src 'none'; script-src 'self' 'unsafe-inline' 'unsafe-eval' blob:; "+
        "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:; connect-src 'self' blob: data:; "+
        "worker-src 'self' blob:; frame-src 'self' blob:; frame-ancestors http://127.0.0.1:5180; form-action 'none'; base-uri 'none'";
    private final ZipFile zip;
    private final HttpServer server;
    DiagramAssets(Path path) throws IOException,NoSuchAlgorithmException {
        var digest=MessageDigest.getInstance("SHA-256");
        try(var in=new DigestInputStream(Files.newInputStream(path),digest)){in.transferTo(OutputStream.nullOutputStream());}
        if(!HASH.equals(HexFormat.of().formatHex(digest.digest())))throw new IOException("Unexpected draw.io checksum");
        zip=new ZipFile(path.toFile());
        try{
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",5182),16);
            server.createContext("/",this::serve);
            server.start();
        }catch(IOException|RuntimeException ex){zip.close();throw ex;}
    }
    private void serve(HttpExchange request) throws IOException {
        try(request){
            String name=request.getRequestURI().getPath().substring(1);
            if(name.isEmpty())name="index.html";
            var entry=zip.getEntry(name);
            if(!"127.0.0.1:5182".equals(request.getRequestHeaders().getFirst("Host"))||
                !"GET".equals(request.getRequestMethod())||entry==null||entry.isDirectory()||
                name.contains("..")||name.startsWith("META-INF/")||name.startsWith("WEB-INF/")||
                !(name.equals("index.html")||name.matches("(js|styles|stencils|shapes|img|images|mxgraph|resources|math4|fonts|templates)/.+"))){
                request.sendResponseHeaders(404,-1);return;
            }
            var h=request.getResponseHeaders();
            h.set("Content-Security-Policy",POLICY);
            h.set("Referrer-Policy","no-referrer");
            h.set("X-Content-Type-Options","nosniff");
            h.set("Cache-Control","no-cache");
            h.set("Content-Type",switch(name.substring(name.lastIndexOf('.')+1)){
                case "js","mjs"->"text/javascript; charset=utf-8";
                case "css"->"text/css";
                case "html"->"text/html; charset=utf-8";
                case "svg"->"image/svg+xml";
                case "txt","properties"->"text/plain; charset=utf-8";
                default->Objects.toString(URLConnection.guessContentTypeFromName(name),"application/octet-stream");
            });
            request.sendResponseHeaders(200,entry.getSize());
            try(var in=zip.getInputStream(entry)){in.transferTo(request.getResponseBody());}
        }
    }
    @Override public void close() throws IOException {server.stop(0);zip.close();}
}
