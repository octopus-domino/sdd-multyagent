package org.sdd.orchestrator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.sdd.common.Input;
import org.sdd.common.LocalEndpoint;
import org.springframework.stereotype.Component;

/** Единый каталог профессиональных паспортов. Назначения моделей хранятся отдельно. */
@Component
public final class RoleRegistry {
    /** Роль, текст паспорта, хеш и назначенный профиль модели. */
    public record Role(String role,String contract,String contractSha256,String profile) {}
    public record Passport(String version,String mission,String contract,String sha256){}
    private static final List<String> EXECUTORS=List.of("architect","analyst","lead","developer","qa","sdet","devops","operations");
    private static final Map<String,Passport> PASSPORTS=loadPassports();
    public static Map<String,Passport> passports(){return PASSPORTS;}
    private static String resource(String role){
        try(var stream=RoleRegistry.class.getResourceAsStream("/roles/"+role+".md")){
            if(stream==null)throw new IllegalStateException("Missing role "+role);
            byte[] raw=stream.readNBytes(16001);
            if(raw.length==0||raw.length>16000)throw new IllegalStateException("Invalid role length "+role);
            return new String(raw,StandardCharsets.UTF_8).replace("\r\n","\n");
        }catch(IOException ex){throw new IllegalStateException("Cannot read "+role,ex);}
    }
    private static Map<String,Passport> loadPassports(){
        var result=new LinkedHashMap<String,Passport>();
        var names=new java.util.ArrayList<>(EXECUTORS);
        names.add("frontend");
        for(String name:names){
            String text=resource(name);
            String[] parts=text.split("\n\n",4);
            if(parts.length!=4||!parts[0].startsWith("# ")||!parts[1].matches("Версия [0-9]+[.][0-9]+")||
                parts[2].isBlank()||!parts[3].startsWith("## "))throw new IllegalStateException("Invalid passport "+name);
            result.put(name,new Passport(parts[1].substring("Версия ".length()),parts[2],text,Workflow.hash(text)));
        }
        return Map.copyOf(result);
    }
    /** Фиксированный каталог ролей. */
    private final Map<String,Role> roles;
    /** Хеш графа, паспортов и политики формирования контекста. */
    private final String digest;
    /** Общие правила, обязательные для каждой роли. */
    private final String teamContract;

    /** Проверяет настройки; отсутствие профиля запрещает запуск, а не вызывает случайный выбор модели. */
    @org.springframework.beans.factory.annotation.Autowired
    public RoleRegistry(OrchestratorSettings settings) {
        Input.identifier(settings.scope());
        LocalEndpoint.validate(settings.knowledgeEndpoint());
        LocalEndpoint.validate(settings.gatewayEndpoint());
        LocalEndpoint.validate(settings.toolEndpoint());
        if(settings.artifactValidateToken()==null || settings.artifactValidateToken().length()<32 || settings.artifactValidateToken().equals(settings.toolEvidenceToken())
                || settings.validationPolicySha256()==null || !settings.validationPolicySha256().matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid artifact validation configuration");
        if(settings.toolEvidenceToken()==null || settings.toolEvidenceToken().length()<32) throw new IllegalArgumentException("Invalid tool evidence configuration");
        if(settings.knowledgeToken()==null || settings.knowledgeToken().length()<32
                || settings.gatewayToken()==null || settings.gatewayToken().length()<32
                || !List.of("lexical","hybrid").contains(settings.searchMode())
                || settings.maxOutputTokens()<1 || settings.maxOutputTokens()>8192
                || settings.timeoutSeconds()<1 || settings.timeoutSeconds()>300
                || settings.profiles()==null) throw new IllegalArgumentException("Invalid orchestrator configuration");
        Map<String,Role> result=new LinkedHashMap<>();
        for(String role:EXECUTORS){
            String profile=Input.identifier(settings.profiles().get(role));
            Passport passport=PASSPORTS.get(role);
            result.put(role,new Role(role,passport.contract(),passport.sha256(),profile));
        }
        roles=Map.copyOf(result);
        teamContract=resource("team");
        StringBuilder manifest=new StringBuilder("workflow-0.7-product-story-analyst-review|").append(settings.validationPolicySha256()).append('|').append(Workflow.hash(teamContract)).append('|').append(settings.searchMode()).append('|')
                .append(settings.maxOutputTokens()).append('|').append(Workflow.STEPS);
        for(Workflow.Step step:Workflow.STEPS)manifest.append('|').append(Workflow.hash(ArtifactValidation.instruction(step)));
        result.forEach((key,value)->manifest.append('|').append(key).append(':')
                .append(value.contractSha256()).append(':').append(value.profile()));
        digest=Workflow.hash(manifest.toString());
    }

    /** Project settings can select a model. Only the trusted catalogue supplies role instructions. */
    public RoleRegistry specialize(Map<String,String> profiles){
        if(!roles.keySet().equals(profiles.keySet()))throw new IllegalArgumentException("Invalid role mapping");
        Map<String,Role> selected=new LinkedHashMap<>();
        for(var base:roles.values()){
            String id=base.role();
            selected.put(id,new Role(id,base.contract(),base.contractSha256(),Input.identifier(profiles.get(id))));
        }
        return new RoleRegistry(this,selected);
    }
    private RoleRegistry(RoleRegistry base,Map<String,Role> selected){
        roles=Map.copyOf(selected);
        teamContract=base.teamContract;
        digest=Workflow.hash(base.digest+new java.util.TreeMap<>(roles));
    }

    /** Получает роль из фиксированного графа. */
    public Role role(String id) { return roles.get(id); }
    /** Список метаданных без внутренних текстов и секретов. */
    public List<Map<String,String>> list() {
        return roles.values().stream().sorted(java.util.Comparator.comparing(Role::role))
                .map(r->Map.of("role",r.role(),"contractSha256",r.contractSha256(),"profile",r.profile())).toList();
    }
    /** Закреплённая редакция графа и паспортов. */
    public String digest() { return digest; }
    /** Общие правила цифровых двойников. */
    public String teamContract() { return teamContract; }
}
