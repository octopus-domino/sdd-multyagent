package org.sdd.orchestrator.bpmn;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Team-scoped authoring storage, CAS updates and immutable saved revisions. No execution. */
@Repository
@ConditionalOnProperty(name="sdd.bpmn.authoring.enabled",havingValue="true")
public class ProcessDraftStore {
    public record Draft(UUID id,UUID groupId,String name,String templateId,Integer templateRevision,int version,
                        String sha256,String xml,String updatedAt){}
    public record Revision(int version,String name,String sha256,String author,String createdAt){}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TemplateCatalog templates;
    public ProcessDraftStore(JdbcTemplate jdbc,PlatformTransactionManager manager,TemplateCatalog templates){
        this.jdbc=jdbc;this.templates=templates;tx=new TransactionTemplate(manager);tx.setTimeout(20);
        Boolean safe=jdbc.queryForObject("SELECT NOT (rolsuper OR rolbypassrls) FROM pg_roles WHERE rolname=current_user",Boolean.class);
        Integer tables=jdbc.queryForObject("""
            SELECT count(*)::int FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
            WHERE n.nspname='orchestration' AND c.relname IN ('bpmn_draft','bpmn_draft_revision')
            AND c.relrowsecurity AND c.relforcerowsecurity AND c.relowner<>(SELECT oid FROM pg_roles WHERE rolname=current_user)
            """,Integer.class);
        if(!Boolean.TRUE.equals(safe)||!Integer.valueOf(2).equals(tables))throw new IllegalStateException("Restricted BPMN schema required");
    }
    private <T> T scoped(Access.Identity actor,String team,Supplier<T> action){
        return tx.execute(status->{
            jdbc.queryForObject("SELECT set_config('sdd.scope',?,true)",String.class,actor.scope());
            jdbc.queryForObject("SELECT set_config('sdd.team',?,true)",String.class,team);
            return action.get();
        });
    }
    private static Draft row(java.sql.ResultSet rs,boolean full) throws java.sql.SQLException {
        return new Draft(rs.getObject("id",UUID.class),rs.getObject("group_id",UUID.class),rs.getString("name"),
            rs.getString("template_id"),(Integer)rs.getObject("template_revision"),rs.getInt("version"),rs.getString("sha256"),
            full?rs.getString("xml"):"",rs.getTimestamp("updated_at").toInstant().toString());
    }
    private static final String META="id,group_id,name,template_id,template_revision,version,sha256,updated_at";
    private Draft getCurrent(String scope,String team,UUID id){
        var rows=jdbc.query("SELECT "+META+",xml FROM orchestration.bpmn_draft WHERE scope=? AND team_id=? AND id=? AND NOT archived",
            (rs,i)->row(rs,true),scope,team,id);
        if(rows.isEmpty())throw new ApiError(HttpStatus.NOT_FOUND,"bpmn-draft-not-found");return rows.getFirst();
    }
    public List<Draft> list(Access.Identity actor,String team){
        return scoped(actor,team,()->jdbc.query("SELECT "+META+" FROM orchestration.bpmn_draft WHERE scope=? AND team_id=? AND NOT archived ORDER BY updated_at DESC,id LIMIT 200",
            (rs,i)->row(rs,false),actor.scope(),team));
    }
    public List<Draft> packageSnapshot(Access.Identity actor,String team,UUID root){
        return scoped(actor,team,()->{
            var first=getCurrent(actor.scope(),team,root);
            if(!first.id().equals(first.groupId()))throw ApiError.invalid("bpmn-publish-package-root");
            var rows=jdbc.query("SELECT "+META+",xml FROM orchestration.bpmn_draft WHERE scope=? AND team_id=? AND group_id=? AND NOT archived ORDER BY id",
                (rs,i)->row(rs,true),actor.scope(),team,root);
            if(rows.isEmpty()||rows.size()>40)throw ApiError.invalid("bpmn-package-size");
            return List.copyOf(rows);
        });
    }
    public record ApprovalView(UUID draftId,UUID groupId,String name,int version,String sha256,List<BpmnApprovalProjection.Step> steps){}
    public List<ApprovalView> approvals(Access.Identity actor,String team,UUID group){
        return scoped(actor,team,()->{
            var rows=jdbc.query("SELECT "+META+",xml FROM orchestration.bpmn_draft WHERE scope=? AND team_id=? AND group_id=? AND NOT archived ORDER BY template_id,id",
                (rs,i)->row(rs,true),actor.scope(),team,group);
            if(rows.isEmpty()||rows.stream().noneMatch(d->d.id().equals(group)))throw new ApiError(HttpStatus.NOT_FOUND,"bpmn-draft-not-found");
            return rows.stream().map(d->new ApprovalView(d.id(),d.groupId(),d.name(),d.version(),d.sha256(),BpmnApprovalProjection.extract(d.xml()))).toList();
        });
    }
    public Draft get(Access.Identity actor,String team,UUID id){return scoped(actor,team,()->getCurrent(actor.scope(),team,id));}
    private void lockTeam(String scope,String team){jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",rs->null,scope+"|bpmn|"+team);}
    private void capacity(String scope,String team,int count){
        Integer existing=jdbc.queryForObject("SELECT count(*)::int FROM orchestration.bpmn_draft WHERE scope=? AND team_id=? AND NOT archived",Integer.class,scope,team);
        if(existing==null||existing+count>200)throw ApiError.invalid("bpmn-draft-limit");
    }
    private void insert(Access.Identity actor,String team,UUID id,UUID group,String template,Integer templateRev,String name,String xml){
        String sha=Workflow.hash(xml);
        jdbc.update("""
            INSERT INTO orchestration.bpmn_draft(scope,team_id,id,group_id,template_id,template_revision,name,version,xml,sha256,author)
            VALUES (?,?,?,?,?,?,?,0,?,?,?)
            """,actor.scope(),team,id,group,template,templateRev,name,xml,sha,actor.id());
        revision(actor,team,id,0,name,xml,sha);
    }
    private void revision(Access.Identity actor,String team,UUID id,int version,String name,String xml,String sha){
        jdbc.update("INSERT INTO orchestration.bpmn_draft_revision(scope,team_id,id,version,name,xml,sha256,author) VALUES(?,?,?,?,?,?,?,?)",
            actor.scope(),team,id,version,name,xml,sha,actor.id());
    }
    /** Only the immutable revisions named in this team's publication, even after draft archival. */
    List<Draft> published(Access.Identity actor,String team,BpmnProcessRuntime.Publication publication){
        return scoped(actor,team,()->{
            var result=new ArrayList<Draft>();
            for(var member:publication.sourceMembers()){
                var rows=jdbc.query("""
                    SELECT d.id,d.group_id,r.name,d.template_id,d.template_revision,r.version,r.sha256,r.xml,r.created_at AS updated_at
                    FROM orchestration.bpmn_draft d JOIN orchestration.bpmn_draft_revision r
                      ON r.scope=d.scope AND r.team_id=d.team_id AND r.id=d.id
                    WHERE d.scope=? AND d.team_id=? AND d.group_id=? AND d.id=? AND r.version=?
                    """,(rs,i)->row(rs,true),actor.scope(),team,publication.draftId(),member.draftId(),member.version());
                if(rows.size()!=1||!member.sha256().equals(rows.getFirst().sha256())||
                    !member.sha256().equals(Workflow.hash(rows.getFirst().xml())))
                    throw new ApiError(HttpStatus.CONFLICT,"bpmn-publication-source-mismatch");
                result.add(rows.getFirst());
            }
            if(result.stream().noneMatch(d->d.id().equals(publication.draftId())&&d.version()==publication.draftVersion()&&
                publication.sourceSha256().equals(d.sha256())))throw new ApiError(HttpStatus.CONFLICT,"bpmn-publication-source-mismatch");
            return List.copyOf(result);
        });
    }
    Draft fork(Access.Identity actor,String team,BpmnProcessRuntime.Publication publication,UUID requestId){
        actor.require("process:edit");
        return scoped(actor,team,()->{
            lockTeam(actor.scope(),team);
            UUID group=UUID.nameUUIDFromBytes((publication.id()+"|fork|"+actor.id()+"|"+requestId).getBytes(StandardCharsets.UTF_8));
            var existing=jdbc.query("SELECT "+META+",xml FROM orchestration.bpmn_draft WHERE scope=? AND team_id=? AND id=?",
                (rs,i)->row(rs,true),actor.scope(),team,group);
            if(!existing.isEmpty())return getCurrent(actor.scope(),team,group);
            var pack=published(actor,team,publication);
            capacity(actor.scope(),team,pack.size());
            for(var source:pack){
                boolean root=source.id().equals(publication.draftId());
                UUID id=root?group:UUID.nameUUIDFromBytes((group+"|"+source.id()).getBytes(StandardCharsets.UTF_8));
                insert(actor,team,id,group,source.templateId(),source.templateRevision(),source.name(),source.xml());
            }
            return getCurrent(actor.scope(),team,group);
        });
    }
    public Draft clonePackage(Access.Identity actor,String team,UUID group,String template,int templateRevision){
        return clonePackage(actor,team,group,template,templateRevision,false);
    }
    Draft clonePackage(Access.Identity actor,String team,UUID group,String template,int templateRevision,boolean bmad){
        var source=templates.get(template);
        if(bmad&&!BmadPackage.ROOT.equals(template))throw ApiError.invalid("bpmn-method-package");
        if(source.revision()!=templateRevision)throw new ApiError(HttpStatus.CONFLICT,"bpmn-template-changed");
        return scoped(actor,team,()->{
            lockTeam(actor.scope(),team);
            var prior=jdbc.query("SELECT "+META+",xml FROM orchestration.bpmn_draft WHERE scope=? AND team_id=? AND id=?",
                (rs,i)->row(rs,true),actor.scope(),team,group);
            if(!prior.isEmpty()){
                var root=prior.getFirst();
                if(bmad!=BmadPackage.LABEL.equals(root.name())||!template.equals(root.templateId())||!Integer.valueOf(templateRevision).equals(root.templateRevision()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-draft-conflict");
                return getCurrent(actor.scope(),team,group);
            }
            var pack=templates.packageFor(template);capacity(actor.scope(),team,pack.size());
            var xml=new LinkedHashMap<String,String>();
            for(var t:pack)xml.put(t.id(),templates.xml(t.id()));
            var generated=bmad?BmadPackage.generate(xml):xml;
            for(var t:pack){
                UUID id=t.id().equals(template)?group:UUID.nameUUIDFromBytes((group+"|"+t.id()).getBytes(StandardCharsets.UTF_8));
                insert(actor,team,id,group,t.id(),t.revision(),bmad&&group.equals(id)?BmadPackage.LABEL:t.name(),generated.get(t.id()));
            }
            return getCurrent(actor.scope(),team,group);
        });
    }
    public Draft save(Access.Identity actor,String team,UUID id,int expected,String name,String xml){
        AuthoringXml.check(xml);String hash=Workflow.hash(xml);
        return scoped(actor,team,()->{
            lockTeam(actor.scope(),team);
            if(expected==-1){
                var prior=jdbc.query("SELECT "+META+",xml FROM orchestration.bpmn_draft WHERE scope=? AND team_id=? AND id=?",
                    (rs,i)->row(rs,true),actor.scope(),team,id);
                if(!prior.isEmpty()){
                    var existing=getCurrent(actor.scope(),team,id);
                    if(existing.templateId()==null&&existing.name().equals(name)&&existing.sha256().equals(hash))return existing;
                    throw new ApiError(HttpStatus.CONFLICT,"bpmn-draft-conflict");
                }
                capacity(actor.scope(),team,1);insert(actor,team,id,id,null,null,name,xml);
            }else{
                var old=getCurrent(actor.scope(),team,id);
                if(old.version()!=expected)throw new ApiError(HttpStatus.CONFLICT,"bpmn-draft-conflict");
                if(old.sha256().equals(hash)&&old.name().equals(name))return old;
                if(expected>=1000)throw ApiError.invalid("bpmn-revision-limit");
                int changed=jdbc.update("""
                    UPDATE orchestration.bpmn_draft SET name=?,version=version+1,xml=?,sha256=?,author=?,updated_at=now()
                    WHERE scope=? AND team_id=? AND id=? AND version=? AND NOT archived
                    """,name,xml,hash,actor.id(),actor.scope(),team,id,expected);
                if(changed!=1)throw new ApiError(HttpStatus.CONFLICT,"bpmn-draft-conflict");
                revision(actor,team,id,expected+1,name,xml,hash);
            }
            return getCurrent(actor.scope(),team,id);
        });
    }
    public List<Revision> history(Access.Identity actor,String team,UUID id){
        return scoped(actor,team,()->{getCurrent(actor.scope(),team,id);return jdbc.query("""
            SELECT version,name,sha256,author,created_at FROM orchestration.bpmn_draft_revision
            WHERE scope=? AND team_id=? AND id=? ORDER BY version DESC LIMIT 1001
            """,(rs,i)->new Revision(rs.getInt(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getTimestamp(5).toInstant().toString()),
            actor.scope(),team,id);});
    }
    public Draft revision(Access.Identity actor,String team,UUID id,int version){
        return scoped(actor,team,()->{
            Draft current=getCurrent(actor.scope(),team,id);
            var rows=jdbc.query("SELECT name,xml,sha256,created_at FROM orchestration.bpmn_draft_revision WHERE scope=? AND team_id=? AND id=? AND version=?",
                (rs,i)->new Draft(id,current.groupId(),rs.getString(1),current.templateId(),current.templateRevision(),version,rs.getString(3),rs.getString(2),rs.getTimestamp(4).toInstant().toString()),
                actor.scope(),team,id,version);
            if(rows.isEmpty())throw new ApiError(HttpStatus.NOT_FOUND,"bpmn-revision-not-found");return rows.getFirst();
        });
    }
    public void archive(Access.Identity actor,String team,UUID id,Map<UUID,Integer> expected){
        scoped(actor,team,()->{lockTeam(actor.scope(),team);var current=getCurrent(actor.scope(),team,id);
            if(!id.equals(current.groupId()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-draft-conflict");
            Map<UUID,Integer> actual=new HashMap<>();jdbc.query("SELECT id,version FROM orchestration.bpmn_draft WHERE scope=? AND team_id=? AND group_id=? AND NOT archived",rs->{actual.put(rs.getObject(1,UUID.class),rs.getInt(2));},actor.scope(),team,id);
            if(!actual.equals(expected))throw new ApiError(HttpStatus.CONFLICT,"bpmn-draft-conflict");
            jdbc.update("UPDATE orchestration.bpmn_draft SET archived=true,author=?,updated_at=now() WHERE scope=? AND team_id=? AND group_id=? AND NOT archived",actor.id(),actor.scope(),team,id);return null;});
    }
}
