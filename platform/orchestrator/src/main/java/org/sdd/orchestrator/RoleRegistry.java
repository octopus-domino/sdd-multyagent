package org.sdd.orchestrator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.sdd.common.Input;
import org.sdd.common.LocalEndpoint;
import org.springframework.stereotype.Component;

/** Восемь версионируемых ролевых инструкций, загружаемых из ресурсов сборки. */
@Component
public final class RoleRegistry {
    /** Роль, текст паспорта, хеш и назначенный профиль модели. */
    public record Role(String role,String contract,String contractSha256,String profile) {}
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
        for(String role:List.of("architect","analyst","lead","developer","qa","sdet","devops","operations")) {
            String profile=Input.identifier(settings.profiles().get(role));
            String path="/roles/"+role+".md";
            try(var stream=RoleRegistry.class.getResourceAsStream(path)) {
                if(stream==null) throw new IllegalStateException("Role contract missing");
                String contract=new String(stream.readNBytes(16001),StandardCharsets.UTF_8);
                if(contract.length()>16000 || contract.isBlank()) throw new IllegalStateException("Invalid role contract");
                result.put(role,new Role(role,contract,Workflow.hash(contract),profile));
            } catch(IOException error) { throw new IllegalStateException("Cannot read role contract"); }
        }
        roles=Map.copyOf(result);
        try(var stream=RoleRegistry.class.getResourceAsStream("/roles/team.md")) {
            if(stream==null) throw new IllegalStateException("Team contract missing");
            teamContract=new String(stream.readNBytes(16001),StandardCharsets.UTF_8);
            if(teamContract.isBlank() || teamContract.length()>16000) throw new IllegalStateException("Invalid team contract");
        } catch(IOException error) { throw new IllegalStateException("Cannot read team contract"); }
        StringBuilder manifest=new StringBuilder("workflow-0.7-product-story-analyst-review|").append(settings.validationPolicySha256()).append('|').append(Workflow.hash(teamContract)).append('|').append(settings.searchMode()).append('|')
                .append(settings.maxOutputTokens()).append('|').append(Workflow.STEPS);
        for(Workflow.Step step:Workflow.STEPS)manifest.append('|').append(Workflow.hash(ArtifactValidation.instruction(step)));
        result.forEach((key,value)->manifest.append('|').append(key).append(':')
                .append(value.contractSha256()).append(':').append(value.profile()));
        digest=Workflow.hash(manifest.toString());
    }

    /** Project specialization extends the built-in contract without changing human permissions. */
    public RoleRegistry specialize(Map<String,String> profiles,Map<String,String> focus) {
        return specialize(profiles,focus,Map.of());
    }
    public RoleRegistry specialize(Map<String,String> profiles,Map<String,String> focus,Map<String,String> contracts) {
        if(!contracts.isEmpty()&&!contracts.keySet().equals(roles.keySet()))throw new IllegalArgumentException("Role set");
        if(!roles.keySet().equals(profiles.keySet())||!roles.keySet().containsAll(focus.keySet()))
            throw new IllegalArgumentException("Invalid role mapping");
        Map<String,Role> selected=new LinkedHashMap<>();
        for(var base:roles.values()){
            String extra=focus.getOrDefault(base.role(),"").strip();
            String text=contracts.getOrDefault(base.role(),base.contract())+(extra.isEmpty()?"":"\nСпециализация для проекта в рамках полномочий роли: "+extra);
            selected.put(base.role(),new Role(base.role(),text,Workflow.hash(text),Input.identifier(profiles.get(base.role()))));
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
