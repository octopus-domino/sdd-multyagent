package org.sdd.knowledge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Хранилище неизменяемых редакций, активных политик и пакетов контекста.
 * Область доступа определяется проверенной идентичностью и RLS, а не входными данными агента. */
@Repository
public class KnowledgeStore {
    /** Запрос на сохранение новой редакции. */
    public record Revision(String id, String revision, String title, String source,
                           String sourceRevision, String service, String content, String sha256) {}
    /** Поисковый результат со ссылкой на точный первоисточник и редакцию. */
    public record Hit(String documentId, String revision, int chunkIndex, String title, String source,
                      String sourceRevision, String service, String sha256, String approvalRef, long activationVersion, String content, double score) {
        /** Устойчивый ключ фрагмента. */
        public RankFusion.HitKey key() { return new RankFusion.HitKey(documentId, revision, chunkIndex); }
        /** Присваивает оценку RRF, не изменяя исходный материал. */
        public Hit ranked(double value) {
            return new Hit(documentId, revision, chunkIndex, title, source, sourceRevision, service, sha256, approvalRef, activationVersion, content, value);
        }
    }
    /** Пакет с закреплёнными ссылками. */
    public record ContextPackage(UUID id, String storyId, String mode, boolean truncated, List<Hit> items) {}
    /** Метаданные сохранённого пакета. */
    private record PackageHeader(String storyId, String mode, int count, boolean truncated) {}

    /** Явные фильтры по области и активной редакции применяются даже при включённом RLS. */
    private static final String ACTIVE_CHUNKS = """
            FROM knowledge.chunk c
            JOIN knowledge.revision r USING (scope, document_id, revision)
            JOIN knowledge.document d USING (scope, document_id)
            WHERE c.scope = ? AND d.active_revision = c.revision
            """;
    /** Единое представление доказательного результата. */
    private static final String HIT_COLUMNS = """
            c.document_id, c.revision, c.chunk_index, r.title, r.source, r.source_revision,
            r.service, r.sha256, d.approval_ref, d.activation_version, c.content
            """;
    /** Преобразование строки в типизированный результат. */
    private static final RowMapper<Hit> HIT = (rs, row) -> new Hit(rs.getString("document_id"), rs.getString("revision"),
            rs.getInt("chunk_index"), rs.getString("title"), rs.getString("source"), rs.getString("source_revision"),
            rs.getString("service"), rs.getString("sha256"), rs.getString("approval_ref"), rs.getLong("activation_version"), rs.getString("content"), 0);

    /** JDBC с параметризованными SQL-запросами. */
    private final JdbcTemplate jdbc;
    /** Транзакции чтения обеспечивают единый срез активных редакций. */
    private final TransactionTemplate readTx;
    /** Транзакции записи атомарно обновляют метаданные и фрагменты. */
    private final TransactionTemplate writeTx;
    /** Согласованный срез чтения и записи ссылок пакета. */
    private final TransactionTemplate packageTx;

    /** Проверяет, что приложение не запущено под суперпользователем или ролью BYPASSRLS. */
    public KnowledgeStore(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.readTx = new TransactionTemplate(manager);
        readTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        readTx.setReadOnly(true);
        readTx.setTimeout(15);
        this.writeTx = new TransactionTemplate(manager);
        writeTx.setTimeout(30);
        this.packageTx = new TransactionTemplate(manager);
        packageTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        packageTx.setTimeout(30);
        Boolean bypass = jdbc.queryForObject("SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname=current_user", Boolean.class);
        if (!Boolean.FALSE.equals(bypass)) throw new IllegalStateException("Restricted database role required");
        Integer protectedTables = jdbc.queryForObject("""
            SELECT count(*)::int FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
            WHERE n.nspname='knowledge' AND c.relname IN
            ('document','revision','chunk','activation','context_package','package_item')
            AND c.relrowsecurity AND c.relforcerowsecurity AND c.relowner <> (SELECT oid FROM pg_roles WHERE rolname=current_user)
            """, Integer.class);
        if (!Integer.valueOf(6).equals(protectedTables)) throw new IllegalStateException("RLS schema or database role is not ready");
    }

    /** Устанавливает область только на время транзакции, чтобы не переносить её через пул соединений. */
    private <T> T scoped(TransactionTemplate tx, Access.Identity identity, Supplier<T> action) {
        return tx.execute(status -> {
            jdbc.queryForObject("SELECT set_config('sdd.scope', ?, true)", String.class, identity.scope());
            return action.get();
        });
    }

    /** Сохраняет неизменяемую редакцию целиком или не сохраняет ничего. Не активирует её. */
    public void importRevision(Access.Identity identity, Revision revision, List<String> chunks,
                               List<String> vectors, String digest) {
        try {
            scoped(writeTx, identity, () -> {
                String scope = identity.scope();
                jdbc.update("INSERT INTO knowledge.document(scope,document_id) VALUES (?,?) ON CONFLICT DO NOTHING",
                        scope, revision.id());
                jdbc.update("""
                        INSERT INTO knowledge.revision(scope,document_id,revision,title,source,source_revision,service,content,sha256,embedding_digest,created_by)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?)
                        """, scope, revision.id(), revision.revision(), revision.title(), revision.source(),
                        revision.sourceRevision(), revision.service(), revision.content(), revision.sha256(), digest, identity.id());
                for (int i = 0; i < chunks.size(); i++) {
                    jdbc.update("""
                            INSERT INTO knowledge.chunk(scope,document_id,revision,chunk_index,content,embedding)
                            VALUES (?,?,?,?,?,CAST(? AS vector))
                            """, scope, revision.id(), revision.revision(), i, chunks.get(i),
                            vectors.isEmpty() ? null : vectors.get(i));
                }
                return null;
            });
        } catch (DataIntegrityViolationException conflict) {
            throw new ApiError(HttpStatus.CONFLICT, "revision-conflict");
        }
    }

    /** Активирует или отзывает редакцию с проверкой ожидаемого предыдущего состояния и записью истории. */
    public void changeActive(Access.Identity identity, String id, String expected, String next, String evidence) {
        scoped(writeTx, identity, () -> {
            List<String> current = jdbc.query("SELECT active_revision FROM knowledge.document WHERE scope=? AND document_id=? FOR UPDATE",
                    (rs, row) -> rs.getString(1), identity.scope(), id);
            if (current.isEmpty()) throw new ApiError(HttpStatus.NOT_FOUND, "document-not-found");
            if (!java.util.Objects.equals(current.getFirst(), expected)) {
                throw new ApiError(HttpStatus.CONFLICT, "active-revision-changed");
            }
            if (next != null) {
                List<String> authors = jdbc.query("SELECT created_by FROM knowledge.revision WHERE scope=? AND document_id=? AND revision=?",
                        (rs, row) -> rs.getString(1), identity.scope(), id, next);
                if (authors.isEmpty()) throw new ApiError(HttpStatus.NOT_FOUND, "revision-not-found");
                if (identity.id().equals(authors.getFirst())) throw new ApiError(HttpStatus.FORBIDDEN, "self-approval-forbidden");
            }
            jdbc.update("UPDATE knowledge.document SET active_revision=?,approval_ref=?,activation_version=activation_version+1 WHERE scope=? AND document_id=?",
                    next, next == null ? null : evidence, identity.scope(), id);
            jdbc.update("""
                    INSERT INTO knowledge.activation(scope,document_id,previous_revision,next_revision,approval_ref,changed_by)
                    VALUES (?,?,?,?,?,?)
                    """, identity.scope(), id, expected, next, evidence, identity.id());
            return null;
        });
    }

    /** Возвращает только действующую утверждённую оператором редакцию. */
    public Map<String,Object> activeDocument(Access.Identity identity, String id) {
        return scoped(readTx, identity, () -> {
            List<Map<String,Object>> rows = jdbc.query("""
                    SELECT r.document_id,r.revision,r.title,r.source,r.source_revision,r.sha256,d.approval_ref,r.content,r.service
                    FROM knowledge.revision r JOIN knowledge.document d USING(scope,document_id)
                    WHERE r.scope=? AND r.document_id=? AND d.active_revision=r.revision
                    """, (rs, row) -> Map.of("documentId", rs.getString(1), "revision", rs.getString(2),
                    "title", rs.getString(3), "source", rs.getString(4), "sourceRevision", rs.getString(5),
                    "sha256", rs.getString(6), "approvalRef", rs.getString(7), "content", rs.getString(8), "service", rs.getString(9)),
                    identity.scope(), id);
            if (rows.isEmpty()) throw new ApiError(HttpStatus.NOT_FOUND, "document-not-found");
            return rows.getFirst();
        });
    }

    /** Каталог: обычному читателю только активные редакции, редактору и утверждающему также черновики. */
    public Map<String,Object> catalog(Access.Identity identity,int offset) {
        boolean drafts=identity.permissions().contains("write")||identity.permissions().contains("activate");
        return scoped(readTx,identity,()->{
            var rows=jdbc.query("""
                SELECT d.document_id,d.active_revision,r.revision,r.title,r.service,r.sha256
                FROM knowledge.document d JOIN LATERAL (
                  SELECT revision,title,service,sha256 FROM knowledge.revision r
                  WHERE r.scope=d.scope AND r.document_id=d.document_id
                    AND (r.revision=d.active_revision OR (? AND d.active_revision IS NULL))
                  ORDER BY r.created_at DESC,r.revision DESC LIMIT 1
                ) r ON TRUE WHERE d.scope=? ORDER BY d.document_id LIMIT 31 OFFSET ?
                """,(rs,i)->{
                    Map<String,Object> row=new java.util.LinkedHashMap<>();
                    row.put("documentId",rs.getString(1));row.put("activeRevision",rs.getString(2));
                    row.put("revision",rs.getString(3));row.put("title",rs.getString(4));
                    row.put("service",rs.getString(5));row.put("sha256",rs.getString(6));return row;
                },drafts,identity.scope(),offset);
            return Map.of("rows",List.copyOf(rows.subList(0,Math.min(30,rows.size()))),"hasNext",rows.size()>30,"offset",offset);
        });
    }

    /** Пагинированная история для редактора/утверждающего; чтение не изменяет активацию. */
    public Map<String,Object> revisionPage(Access.Identity identity,String id,int offset) {
        return scoped(readTx,identity,()->{
            var rows=jdbc.query("""
                SELECT r.revision,r.sha256,r.source_revision,(r.revision=d.active_revision) IS TRUE,r.title,r.service
                FROM knowledge.revision r JOIN knowledge.document d USING(scope,document_id)
                WHERE r.scope=? AND r.document_id=? ORDER BY r.created_at DESC,r.revision DESC LIMIT 31 OFFSET ?
                """,(rs,i)->Map.<String,Object>of("revision",rs.getString(1),"sha256",rs.getString(2),
                    "sourceRevision",rs.getString(3),"active",rs.getBoolean(4),"title",rs.getString(5),"service",rs.getString(6)),
                identity.scope(),id,offset);
            return Map.of("rows",List.copyOf(rows.subList(0,Math.min(30,rows.size()))),"hasNext",rows.size()>30,"offset",offset);
        });
    }

    /** Чтение точной редакции, включая неактивную; доступ ограничен редактором/утверждающим. */
    public Map<String,Object> revisionDocument(Access.Identity identity,String id,String revision) {
        return scoped(readTx,identity,()->{
            var rows=jdbc.query("""
                SELECT r.document_id,r.revision,r.title,r.source,r.source_revision,r.service,r.sha256,r.content,
                    (r.revision=d.active_revision) IS TRUE
                FROM knowledge.revision r JOIN knowledge.document d USING(scope,document_id)
                WHERE r.scope=? AND r.document_id=? AND r.revision=?
                """,(rs,i)->Map.<String,Object>of("documentId",rs.getString(1),"revision",rs.getString(2),
                    "title",rs.getString(3),"source",rs.getString(4),"sourceRevision",rs.getString(5),
                    "service",rs.getString(6),"sha256",rs.getString(7),"content",rs.getString(8),"active",rs.getBoolean(9)),
                identity.scope(),id,revision);
            if(rows.isEmpty())throw new ApiError(HttpStatus.NOT_FOUND,"revision-not-found");
            return rows.getFirst();
        });
    }

    /** Получает историю редакций без содержимого; доступно только владельцу записи. */
    public List<Map<String,Object>> revisions(Access.Identity identity, String id) {
        return scoped(readTx, identity, () -> jdbc.query("""
                SELECT r.revision,r.sha256,r.source_revision,(r.revision=d.active_revision) IS TRUE AS active
                FROM knowledge.revision r JOIN knowledge.document d USING(scope,document_id)
                WHERE r.scope=? AND r.document_id=? ORDER BY r.created_at,r.revision
                """, (rs, row) -> Map.of("revision", rs.getString(1), "sha256", rs.getString(2),
                "sourceRevision", rs.getString(3), "active", rs.getBoolean(4)), identity.scope(), id));
    }

    /** Выполняет независимые поисковые запросы на согласованном срезе. */
    public List<Hit> search(Access.Identity identity, String query, String service, String vector, String digest, int limit) {
        return scoped(readTx, identity, () -> searchInTransaction(identity, query, service, vector, digest, limit));
    }

    /** Точный и полнотекстовый поиск объединяется с векторным поиском методом RRF. */
    private List<Hit> searchInTransaction(Access.Identity identity, String query, String service, String vector, String digest, int limit) {
        if (vector != null) {
            Integer missing = jdbc.queryForObject("""
                    SELECT count(*)::int FROM knowledge.revision r JOIN knowledge.document d USING(scope,document_id)
                    WHERE r.scope=? AND d.active_revision=r.revision AND r.service IN ('ALL',?)
                    AND r.embedding_digest IS DISTINCT FROM ?
                    """, Integer.class, identity.scope(), service, digest);
            if (missing == null || missing > 0) throw ApiError.unavailable("embedding-index-incomplete");
        }
        int candidates = Math.min(100, limit * 4);
        List<Hit> lexical = jdbc.query("SELECT " + HIT_COLUMNS + ACTIVE_CHUNKS + """
                AND r.service IN ('ALL',?) AND (c.search_text @@ plainto_tsquery('simple', ?) OR position(lower(?) in lower(c.content)) > 0)
                ORDER BY (position(lower(?) in lower(c.content)) > 0) DESC,
                ts_rank_cd(c.search_text, plainto_tsquery('simple', ?)) DESC,
                c.document_id,c.revision,c.chunk_index LIMIT ?
                """, HIT, identity.scope(), service, query, query, query, query, candidates);
        List<Hit> semantic = vector == null ? List.of() : jdbc.query("SELECT " + HIT_COLUMNS + ACTIVE_CHUNKS + """
                AND r.service IN ('ALL',?) AND r.embedding_digest=? AND c.embedding IS NOT NULL
                ORDER BY c.embedding <=> CAST(? AS vector),c.document_id,c.revision,c.chunk_index LIMIT ?
                """, HIT, identity.scope(), service, digest, vector, candidates);
        Map<RankFusion.HitKey, Hit> hits = new HashMap<>();
        lexical.forEach(hit -> hits.put(hit.key(), hit));
        semantic.forEach(hit -> hits.put(hit.key(), hit));
        return RankFusion.fuse(List.of(lexical.stream().map(Hit::key).toList(), semantic.stream().map(Hit::key).toList()), limit)
                .stream().map(ranked -> hits.get(ranked.key()).ranked(ranked.score())).toList();
    }

    /** Сохраняет ссылки на активные редакции, ограничивает объём передаваемого текста. */
    public ContextPackage createPackage(Access.Identity identity, String storyId, String mode,
                                        String query, String service, String vector, String digest, int limit, int maxChars, String key) {
        return scoped(packageTx, identity, () -> {
            UUID packageId=key==null?UUID.randomUUID():packageKey(identity.scope(),identity.id(),key,storyId,mode,query,service,digest,limit,maxChars);
            if(key!=null&&Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT FROM knowledge.context_package WHERE scope=? AND package_id=? AND created_by=?)
                    """,Boolean.class,identity.scope(),packageId,identity.id())))return loadPackage(identity,packageId);
            // Один SQL-срез на всю операцию: сначала поиск, затем запись ссылок на найденные версии.
            List<Hit> ranked = searchInTransaction(identity, query, service, vector, digest, limit);
            List<Hit> selected = new ArrayList<>();
            int chars = 0;
            for (Hit hit : ranked) {
                if (chars + hit.content().length() > maxChars) break;
                selected.add(hit);
                chars += hit.content().length();
            }
            boolean truncated = selected.size() < ranked.size();
            jdbc.update("""
                    INSERT INTO knowledge.context_package(scope,package_id,story_id,created_by,mode,item_count,truncated)
                    VALUES (?,?,?,?,?,?,?)
                    """, identity.scope(), packageId, storyId, identity.id(), mode, selected.size(), truncated);
            for (int i = 0; i < selected.size(); i++) {
                Hit hit = selected.get(i);
                jdbc.update("""
                        INSERT INTO knowledge.package_item(scope,package_id,position,document_id,revision,chunk_index,score,activation_version)
                        VALUES (?,?,?,?,?,?,?,?)
                        """, identity.scope(), packageId, i, hit.documentId(), hit.revision(), hit.chunkIndex(), hit.score(), hit.activationVersion());
            }
            return loadPackage(identity, packageId);
        });
    }

    static UUID packageKey(Object... values) {
        var key=new StringBuilder("knowledge-package-v1");
        for(Object value:values){
            String s=String.valueOf(value);
            key.append('|').append(s.length()).append(':').append(s);
        }
        return UUID.nameUUIDFromBytes(key.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** При каждом чтении проверяет текущую применимость и принадлежность пакета вызывающей стороне. */
    public ContextPackage getPackage(Access.Identity identity, UUID id) {
        return scoped(readTx, identity, () -> loadPackage(identity, id));
    }

    /** Не возвращает частичный пакет, если хотя бы один источник отозван или заменён. */
    private ContextPackage loadPackage(Access.Identity identity, UUID id) {
        List<PackageHeader> headers = jdbc.query("""
                SELECT story_id,mode,item_count,truncated FROM knowledge.context_package
                WHERE scope=? AND package_id=? AND created_by=?
                """, (rs, row) -> new PackageHeader(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getBoolean(4)),
                identity.scope(), id, identity.id());
        if (headers.isEmpty()) throw new ApiError(HttpStatus.NOT_FOUND, "package-not-found");
        PackageHeader header = headers.getFirst();
        List<Hit> items = jdbc.query("SELECT " + HIT_COLUMNS + ",p.score " + """
                FROM knowledge.package_item p
                JOIN knowledge.chunk c USING(scope,document_id,revision,chunk_index)
                JOIN knowledge.revision r USING(scope,document_id,revision)
                JOIN knowledge.document d USING(scope,document_id)
                WHERE p.scope=? AND p.package_id=? AND d.active_revision=c.revision AND d.activation_version=p.activation_version ORDER BY p.position
                """, (rs, row) -> HIT.mapRow(rs, row).ranked(rs.getDouble("score")), identity.scope(), id);
        if (items.size() != header.count()) throw new ApiError(HttpStatus.CONFLICT, "package-stale");
        return new ContextPackage(id, header.storyId(), header.mode(), header.truncated(), items);
    }
}
