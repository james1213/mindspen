package app.mindspen.server.sync;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Magazyn rekordów w PostgreSQL (tabela `records`). Wymaga aktywnej transakcji. */
@Repository
public class JdbcRecordStore implements RecordStore {

    /** Klucz blokady doradczej serializującej zapisy synchronizacji. */
    private static final long WRITE_LOCK = 7_301_001L;

    private static final String COLUMNS = """
            entity, id, data, version, content_version, seq, created_at, created_by, updated_at, updated_by, deleted
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    public JdbcRecordStore(JdbcClient jdbc, JsonMapper json, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.json = json;
        this.events = events;
    }

    @Override
    public void lockForWrite() {
        jdbc.sql("select pg_advisory_xact_lock(?)").param(WRITE_LOCK).query().singleRow();
    }

    @Override
    public long nextSeq() {
        events.publishEvent(new SyncWriteEvent());
        return jdbc.sql("select nextval('sync_seq')").query(Long.class).single();
    }

    @Override
    public Optional<StoredRecord> find(EntityType entity, UUID id) {
        if (id == null) return Optional.empty();
        return jdbc.sql("select " + COLUMNS + " from records where entity = ? and id = ?")
                .params(entity.json, id)
                .query(this::map)
                .optional();
    }

    @Override
    public void insert(StoredRecord r) {
        jdbc.sql("""
                        insert into records (entity, id, data, version, content_version, seq, created_at, created_by,
                                             updated_at, updated_by, deleted, scope_notebook_id, owner_id,
                                             member_user_id, note_id, position)
                        values (?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(r.entity.json, r.id, r.data.toString(), r.version, r.contentVersion, r.seq, ts(r.createdAt),
                        r.createdBy, ts(r.updatedAt), r.updatedBy, r.deleted, r.scopeNotebookId, r.ownerId(),
                        r.memberUserId(), r.noteId(), r.position())
                .update();
    }

    @Override
    public void update(StoredRecord r) {
        jdbc.sql("""
                        update records set data = ?::jsonb, version = ?, content_version = ?, seq = ?, updated_at = ?,
                                           updated_by = ?, deleted = ?, scope_notebook_id = ?, owner_id = ?,
                                           member_user_id = ?, note_id = ?, position = ?
                        where entity = ? and id = ?
                        """)
                .params(r.data.toString(), r.version, r.contentVersion, r.seq, ts(r.updatedAt), r.updatedBy, r.deleted,
                        r.scopeNotebookId, r.ownerId(), r.memberUserId(), r.noteId(), r.position(), r.entity.json, r.id)
                .update();
    }

    @Override
    public Optional<String> memberRole(UUID notebookId, UUID userId) {
        return jdbc.sql("""
                        select data ->> 'role' from records
                        where entity = 'notebookMember' and scope_notebook_id = ? and member_user_id = ? and not deleted
                        """)
                .params(notebookId, userId)
                .query(String.class)
                .optional();
    }

    @Override
    public Set<UUID> memberIds(UUID notebookId) {
        if (notebookId == null) return Set.of();
        return new HashSet<>(jdbc.sql("""
                        select member_user_id from records
                        where entity = 'notebookMember' and scope_notebook_id = ? and not deleted
                        """)
                .param(notebookId)
                .query(UUID.class)
                .list());
    }

    @Override
    public List<StoredRecord> membershipsOf(UUID userId) {
        return jdbc.sql("select " + COLUMNS + """
                         from records where entity = 'notebookMember' and member_user_id = ? and not deleted
                        """)
                .param(userId)
                .query(this::map)
                .list();
    }

    @Override
    public Optional<String> noteRole(UUID noteId, UUID userId) {
        return jdbc.sql("select data ->> 'role' from records where entity = 'noteMember' and note_id = ? and member_user_id = ? and not deleted")
                .params(noteId, userId)
                .query(String.class)
                .optional();
    }

    @Override
    public Set<UUID> noteMemberIds(UUID noteId) {
        return new HashSet<>(jdbc.sql("select member_user_id from records where entity = 'noteMember' and note_id = ? and not deleted")
                .param(noteId).query(UUID.class).list());
    }

    @Override
    public List<StoredRecord> noteMembershipsOf(UUID userId) {
        return jdbc.sql("select " + COLUMNS + " from records where entity = 'noteMember' and member_user_id = ? and not deleted")
                .param(userId)
                .query(this::map)
                .list();
    }

    @Override
    public void resendNote(UUID noteId) {
        events.publishEvent(new SyncWriteEvent());
        jdbc.sql("update records r set seq = s.seq" + withNewSeq("((entity = 'note' and id = ?) "
                        + "or (entity in ('block', 'attachment', 'noteMember') and note_id = ?))"))
                .params(noteId, noteId)
                .update();
    }

    /**
     * Urządzenie, które właśnie nauczyło się udostępnionych notatek, ma już kursor dalej niż starsze udostępnienia.
     * Nowy seq dla nich — i dla członków notatek z notatników tej osoby — sprawia, że dostanie je w zwykłym pull.
     */
    public void resendNoteSharing(UUID userId) {
        events.publishEvent(new SyncWriteEvent());
        jdbc.sql("update records r set seq = s.seq" + withNewSeq("""
                        ((entity in ('note', 'block', 'attachment') and coalesce(note_id, id) in (
                            select nm.note_id from records nm where nm.entity = 'noteMember' and nm.member_user_id = ? and not nm.deleted))
                        or (entity = 'noteMember' and (member_user_id = ? or scope_notebook_id in (
                            select m.scope_notebook_id from records m
                            where m.entity = 'notebookMember' and m.member_user_id = ? and not m.deleted))))
                        """))
                .params(userId, userId, userId)
                .update();
    }

    @Override
    public List<StoredRecord> liveChildren(EntityType parentEntity, UUID parentId) {
        String where = childrenOf(parentEntity);
        if (where == null) return List.of();
        return jdbc.sql("select " + COLUMNS + " from records where not deleted and " + where)
                .param(parentId)
                .query(this::map)
                .list();
    }

    /** Warunek SQL na rekordy podrzędne (jeden parametr: id rodzica); null — encja nie ma podrzędnych. */
    private static String childrenOf(EntityType parentEntity) {
        return switch (parentEntity) {
            case NOTE -> "entity in ('block', 'attachment', 'noteTag', 'noteMember') and note_id = ?";
            case TAG -> "entity = 'noteTag' and data ->> 'tagId' = ?::text";
            case NOTEBOOK -> "entity = 'notebookMember' and scope_notebook_id = ?";
            default -> null;
        };
    }

    /** Podzapytanie `s` z nowym seq dla każdego żywego rekordu spełniającego warunek, kolejno po encji i id. */
    private static String withNewSeq(String where) {
        return " from (select o.entity, o.id, nextval('sync_seq') as seq from ("
                + "select entity, id from records where not deleted and " + where
                + " order by (entity || id::text) collate \"C\") o) s where r.entity = s.entity and r.id = s.id";
    }

    @Override
    public void moveNoteContent(UUID noteId, UUID notebookId) {
        events.publishEvent(new SyncWriteEvent());
        jdbc.sql("update records r set seq = s.seq, scope_notebook_id = ?"
                        + withNewSeq("entity in ('block', 'attachment', 'noteMember') and note_id = ?"))
                .params(notebookId, noteId)
                .update();
    }

    @Override
    public void deleteLiveChildren(EntityType parentEntity, UUID parentId, UUID userId, Instant now) {
        String where = childrenOf(parentEntity);
        if (where == null) return;
        events.publishEvent(new SyncWriteEvent());
        jdbc.sql("update records r set deleted = true, version = r.version + 1, seq = s.seq, updated_at = ?, updated_by = ?"
                        + withNewSeq(where))
                .params(ts(now), userId, parentId)
                .update();
    }

    /** Własne notatniki użytkownika, razem ze Skrzynką (jeden parametr: id użytkownika). */
    private static final String OWN_NOTEBOOKS = "(select m.scope_notebook_id from records m "
            + "where m.entity = 'notebookMember' and m.member_user_id = ? and not m.deleted and m.data ->> 'role' = 'owner')";

    /** Rekord bez treści: zostaje tylko to, czego klienci potrzebują, żeby usunąć go u siebie. */
    private static final String WITHOUT_CONTENT = """
            case r.entity
                when 'note' then r.data || '{"title": null}'::jsonb
                when 'block' then r.data || '{"text": "", "marks": []}'::jsonb
                when 'attachment' then r.data || '{"fileName": "-"}'::jsonb
                when 'notebook' then r.data || '{"name": "-"}'::jsonb
                when 'tag' then r.data || '{"name": "-"}'::jsonb
                else r.data
            end
            """;

    /**
     * Usuwa na zawsze wszystko, co należy do użytkownika: notatki (także z kosza) i załączniki z jego notatników, same
     * notatniki poza Skrzynką, z ich członkostwami, oraz tagi. Zbiorczo — to mogą być setki tysięcy rekordów. Zostają
     * tombstones, żeby inne urządzenia też wszystko usunęły, ale już bez treści; znika też treść rekordów usuniętych
     * wcześniej i zapamiętanych wyników operacji.
     */
    public void eraseOwned(UUID userId, Instant now) {
        events.publishEvent(new SyncWriteEvent());
        jdbc.sql("update records r set data = " + WITHOUT_CONTENT
                        + " where r.deleted and (r.scope_notebook_id in " + OWN_NOTEBOOKS + " or r.owner_id = ?)")
                .params(userId, userId)
                .update();
        // Kolejność seq: najpierw zawartość, potem notatniki, na końcu członkostwa, od których zależy widoczność
        jdbc.sql("with own as materialized " + OWN_NOTEBOOKS + """
                        , removable as materialized (
                            select id from records
                            where entity = 'notebook' and id in (select scope_notebook_id from own) and data ->> 'kind' <> 'inbox'
                        ), doomed as materialized (
                            select entity, id from records
                            where not deleted and (
                                (entity in ('note', 'block', 'attachment', 'noteMember') and scope_notebook_id in (select scope_notebook_id from own))
                                or (entity in ('notebook', 'notebookMember') and scope_notebook_id in (select id from removable))
                                or (entity in ('tag', 'noteTag') and owner_id = ?)
                                or (entity = 'noteTag' and note_id in (
                                    select n.id from records n
                                    where n.entity = 'note' and n.scope_notebook_id in (select scope_notebook_id from own))))
                        ), numbered as materialized (
                            select o.entity, o.id, nextval('sync_seq') as seq from (
                                select entity, id from doomed
                                order by case entity when 'note' then 1 when 'notebook' then 3 when 'noteMember' then 4 when 'notebookMember' then 5 else 2 end,
                                         (entity || id::text) collate "C") o
                        )
                        update records r set deleted = true, version = r.version + 1, seq = s.seq, updated_at = ?, updated_by = ?, data =
                        """ + WITHOUT_CONTENT + " from numbered s where r.entity = s.entity and r.id = s.id")
                .params(userId, userId, ts(now), userId)
                .update();
        jdbc.sql("delete from processed_ops where user_id = ?").param(userId).update();
    }

    @Override
    public boolean hasLiveNotes(UUID notebookId) {
        return jdbc.sql("select exists (select 1 from records where entity = 'note' and not deleted and data ->> 'notebookId' = ?::text)")
                .param(notebookId)
                .query(Boolean.class)
                .single();
    }

    @Override
    public Optional<StoredRecord> nextLiveBlock(UUID noteId, String afterPosition) {
        return jdbc.sql("select " + COLUMNS + """
                         from records
                        where entity = 'block' and note_id = ? and not deleted and position > ?
                        order by position, id limit 1
                        """)
                .params(noteId, afterPosition)
                .query(this::map)
                .optional();
    }

    @Override
    public Optional<ProcessedOp> processed(UUID opId) {
        return jdbc.sql("select user_id, result from processed_ops where op_id = ?")
                .param(opId)
                .query((rs, n) -> new ProcessedOp(rs.getObject("user_id", UUID.class),
                        (ObjectNode) json.readTree(rs.getString("result"))))
                .optional();
    }

    @Override
    public void saveProcessed(UUID opId, UUID userId, ObjectNode result, Instant now) {
        jdbc.sql("insert into processed_ops (op_id, user_id, result, created_at) values (?, ?, ?::jsonb, ?)")
                .params(opId, userId, result.toString(), ts(now))
                .update();
    }

    @Override
    public void addRevocation(long seq, UUID userId, EntityType entity, UUID recordId) {
        jdbc.sql("insert into revocations (seq, user_id, entity, record_id) values (?, ?, ?, ?)")
                .params(seq, userId, entity.json, recordId)
                .update();
    }

    @Override
    public Optional<String> displayName(UUID userId) {
        return jdbc.sql("select display_name from users where id = ?").param(userId).query(String.class).optional();
    }

    StoredRecord map(ResultSet rs, int rowNum) throws SQLException {
        EntityType entity = EntityType.fromJson(rs.getString("entity")).orElseThrow();
        StoredRecord r = new StoredRecord(entity, rs.getObject("id", UUID.class));
        r.data = (ObjectNode) json.readTree(rs.getString("data"));
        r.version = rs.getLong("version");
        long cv = rs.getLong("content_version");
        r.contentVersion = rs.wasNull() ? null : cv;
        r.seq = rs.getLong("seq");
        r.createdAt = rs.getObject("created_at", OffsetDateTime.class).toInstant();
        r.createdBy = rs.getObject("created_by", UUID.class);
        r.updatedAt = rs.getObject("updated_at", OffsetDateTime.class).toInstant();
        r.updatedBy = rs.getObject("updated_by", UUID.class);
        r.deleted = rs.getBoolean("deleted");
        return r;
    }

    static OffsetDateTime ts(Instant i) {
        return i == null ? null : i.atOffset(ZoneOffset.UTC);
    }
}
