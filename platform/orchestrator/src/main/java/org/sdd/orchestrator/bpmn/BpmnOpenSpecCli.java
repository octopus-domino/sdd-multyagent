package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;

/** Local, explicitly admitted official CLI. Only the validate command is executed on a disposable projection. */
public final class BpmnOpenSpecCli {
    public static final String VERSION="2.3.0";
    private final Path node,cli,lock;
    private final String lockSha;
    private BpmnOpenSpecCli(Path node,Path cli,Path lock,String lockSha){
        this.node=node;this.cli=cli;this.lock=lock;this.lockSha=lockSha;
    }
    private static ApiError unavailable(String code){return ApiError.unavailable(code);}
    public static BpmnOpenSpecCli admitted(){
        try{
            String root=System.getenv("LOCALAPPDATA");
            Path install=Path.of(root,"SDD-LocalPilot","openspec-cli").toRealPath();
            Path node=Path.of(System.getenv("SDD_OPENSPEC_NODE_EXE")).toRealPath();
            Path cli=Path.of(System.getenv("SDD_OPENSPEC_CLI")).toRealPath();
            Path expected=install.resolve("node_modules/@fission-ai/openspec/bin/openspec.js").toRealPath();
            Path lock=install.resolve("package-lock.json").toRealPath();
            String sha=System.getenv("SDD_OPENSPEC_LOCK_SHA256");
            if(!node.isAbsolute()||!node.getFileName().toString().equalsIgnoreCase("node.exe")||!Files.isRegularFile(node)||
                !cli.equals(expected)||!cli.startsWith(install)||!lock.startsWith(install)||sha==null||!sha.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException();
            var instance=new BpmnOpenSpecCli(node,cli,lock,sha);
            instance.verifyPackage();return instance;
        }catch(Exception e){throw unavailable("bpmn-openspec-cli-not-admitted");}
    }
    private void verifyPackage()throws Exception{
        byte[] raw=Files.readAllBytes(lock);
        if(raw.length>4*1024*1024||!lockSha.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))))throw new IOException();
        var packageJson=new ObjectMapper().readTree(Files.readString(cli.getParent().getParent().resolve("package.json"),StandardCharsets.UTF_8));
        if(!"@fission-ai/openspec".equals(packageJson.path("name").asText())||!VERSION.equals(packageJson.path("version").asText()))throw new IOException();
    }
    /** The lock digest is provenance, not a full executable/dependency integrity audit. */
    public Map<String,Object> validate(UUID run,Map<String,String> files){
        Path temp=null;
        try{
            verifyPackage();temp=Files.createTempDirectory("sdd-openspec-");
            Path home=Files.createDirectory(temp.resolve("home"));
            Path project=Files.createDirectory(temp.resolve("project"));
            Files.createDirectories(project.resolve("openspec/specs"));
            String prefix=BpmnOpenSpec.root(run);
            for(var entry:files.entrySet()){
                String name=entry.getKey();
                if(!name.equals("openspec/config.yaml")&&(!name.startsWith(prefix)||!name.substring(prefix.length()).matches("[a-zA-Z0-9_.-]+(?:/[a-zA-Z0-9_.-]+)*")||name.contains("..")))
                    throw unavailable("bpmn-openspec-path");
                Path target=project.resolve(name).normalize();
                if(!target.startsWith(project))throw unavailable("bpmn-openspec-path");
                Files.createDirectories(target.getParent());Files.writeString(target,entry.getValue(),StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);
            }
            Path versionLog=temp.resolve("version.txt");
            if(run(project,home,versionLog,List.of("--version"))!=0||Files.size(versionLog)>4096||
                !VERSION.equals(Files.readString(versionLog,StandardCharsets.UTF_8).strip()))throw unavailable("bpmn-openspec-cli-version");
            Path validationLog=temp.resolve("validate.txt");
            if(run(project,home,validationLog,List.of("validate",BpmnOpenSpec.changeId(run),"--no-interactive"))!=0)
                throw unavailable("bpmn-openspec-cli-validation-failed");
            // Do not publish model-generated CLI output, and do not claim strict style validation.
            Map<String,String> hashes=new TreeMap<>();files.forEach((path,content)->hashes.put(path,Workflow.hash(content)));
            String snapshot=new ObjectMapper().writeValueAsString(hashes);
            return Map.of("validator","official-openspec","version",VERSION,"status","PASS","mode","STRUCTURAL",
                "dependencyLockSha256",lockSha,"filesSha256",Workflow.hash(snapshot));
        }catch(ApiError e){throw e;}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw unavailable("bpmn-openspec-cli-interrupted");}
        catch(Exception e){throw unavailable("bpmn-openspec-cli-failed");}
        finally{
            if(temp!=null)try(Stream<Path> paths=Files.walk(temp)){
                for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);
            }catch(IOException ignored){/* No secrets were passed; cleanup is best effort. */}
        }
    }
    private int run(Path project,Path home,Path log,List<String> args)throws IOException,InterruptedException{
        List<String> command=new ArrayList<>(List.of(node.toString(),cli.toString()));command.addAll(args);
        ProcessBuilder builder=new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        var env=builder.environment();Map<String,String> original=new HashMap<>(env);env.clear();
        // Keep only OS essentials. No service credentials, model config, npm auth, proxy or Git credentials.
        for(String key:List.of("SystemRoot","WINDIR","COMSPEC","PATHEXT")){
            for(var entry:original.entrySet())if(key.equalsIgnoreCase(entry.getKey()))env.put(entry.getKey(),entry.getValue());
        }
        env.put("PATH",node.getParent().toString());env.put("HOME",home.toString());env.put("USERPROFILE",home.toString());
        env.put("APPDATA",home.toString());env.put("LOCALAPPDATA",home.toString());env.put("TEMP",home.toString());env.put("TMP",home.toString());
        env.put("XDG_CONFIG_HOME",home.toString());env.put("XDG_DATA_HOME",home.toString());env.put("XDG_CACHE_HOME",home.toString());
        env.put("CI","1");env.put("OPENSPEC_TELEMETRY","0");env.put("DO_NOT_TRACK","1");env.put("OPEN_SPEC_INTERACTIVE","0");
        var process=builder.start();process.getOutputStream().close();
        try{
            if(!process.waitFor(45,TimeUnit.SECONDS))throw unavailable("bpmn-openspec-cli-timeout");
            if(Files.size(log)>131072)throw unavailable("bpmn-openspec-cli-output-limit");
            return process.exitValue();
        }finally{
            if(process.isAlive()){
                process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();
                process.waitFor(5,TimeUnit.SECONDS);
            }
        }
    }
}
