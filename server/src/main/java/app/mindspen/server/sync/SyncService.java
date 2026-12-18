package app.mindspen.server.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import app.mindspen.server.error.ApiException;

import static app.mindspen.server.sync.Json.F;

/** Push (przez {@link SyncEngine}) i pull (zapytania na tabeli records). */
@Service
public class SyncService {

    /** Rekordy widoczne dla użytkownika, zmienione po kursorze. Parametry: kursor, użytkownik (3 razy). */
    private static final String VISIBLE_AFTER = """
             from records r
            where r.seq > ? and (
                r.scope_notebook_id in (
                    select m.scope_notebook_id from records m
                    where m.entity = 'notebookMember' and m.member_user_id = ? and not m.deleted)
                or r.owner_id = ?
                or (r.entity = 'notebookMember' and r.member_user_id = ?))
            """;

    private final SyncEngine engine;
    private final JdbcRecordStore store;
    private final JdbcClient jdbc;

    public SyncService(SyncEngine engine, JdbcRecordStore store, JdbcClient jdbc) {
        this.engine = engine;
        this.jdbc = jdbc;
        this.store = store;
    }

    @Transactional
    public ArrayNode push(UUID userId, List<SyncEngine.Change> changes) {
        return engine.push(userId, changes);
    }

    /**
     * Rekordy i wpisy utraty dostępu po kursorze. Jedna migawka (REPEATABLE READ), żeby oba zapytania
     * widziały ten sam stan — inaczej kursor mógłby przeskoczyć niezatwierdzone jeszcze zmiany.
     * `countRemaining` — policz też, ile zmian zostało po tej paczce (do paska postępu; wystarczy w pierwszym żądaniu).
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ObjectNode changes(UUID userId, long cursor, int limit, UUID notebookId, boolean countRemaining) {
        long purged = jdbc.sql("select purged_seq from sync_state where id = 1").query(Long.class).single();
        if (cursor > 0 && cursor < purged) {
            throw new ApiException(HttpStatus.GONE, "cursor_expired",
                    "Kursor jest zbyt stary — zsynchronizuj od początku (cursor=0)");
        }
        List<StoredRecord> records;
        List<ObjectNode> revoked = new ArrayList<>();
        if (notebookId != null) {
            if (store.memberRole(notebookId, userId).isEmpty()) throw ApiException.forbidden();
            records = jdbc.sql("select * from records where scope_notebook_id = ? and seq > ? order by seq limit ?")
                    .params(notebookId, cursor, limit + 1)
                    .query(store::map)
                    .list();
        } else {
            records = jdbc.sql("""
                            select r.*""" + VISIBLE_AFTER + """
                            order by r.seq
                            limit ?
                            """)
                    .params(cursor, userId, userId, userId, limit + 1)
                    .query(store::map)
                    .list();
            jdbc.sql("select seq, entity, record_id from revocations where user_id = ? and seq > ? order by seq limit ?")
                    .params(userId, cursor, limit + 1)
                    .query((rs, n) -> {
                        ObjectNode r = F.objectNode();
                        r.put("entity", rs.getString("entity"));
                        r.put("id", rs.getString("record_id"));
                        r.put("seq", rs.getLong("seq"));
                        return revoked.add(r);
                    })
                    .list();
        }

        // Scalenie obu list po seq i obcięcie do limitu
        ArrayNode outRecords = F.arrayNode();
        ArrayNode outRevoked = F.arrayNode();
        int i = 0;
        int j = 0;
        long last = cursor;
        int taken = 0;
        while (taken < limit && (i < records.size() || j < revoked.size())) {
            boolean takeRecord = j >= revoked.size()
                    || (i < records.size() && records.get(i).seq < revoked.get(j).get("seq").longValue());
            if (takeRecord) {
                StoredRecord r = records.get(i++);
                outRecords.add(r.toJson());
                last = r.seq;
            } else {
                ObjectNode r = revoked.get(j++);
                outRevoked.add(r);
                last = r.get("seq").longValue();
            }
            taken++;
        }
        ObjectNode response = F.objectNode();
        response.set("records", outRecords);
        response.set("revoked", outRevoked);
        response.put("cursor", last);
        boolean hasMore = i < records.size() || j < revoked.size();
        response.put("hasMore", hasMore);
        if (countRemaining) response.put("remaining", hasMore ? countAfter(userId, last, notebookId) : 0);
        return response;
    }

    /** Ile rekordów i wpisów utraty dostępu jest po kursorze (te same warunki co w {@link #changes}). */
    private long countAfter(UUID userId, long cursor, UUID notebookId) {
        if (notebookId != null) {
            return jdbc.sql("select count(*) from records where scope_notebook_id = ? and seq > ?")
                    .params(notebookId, cursor).query(Long.class).single();
        }
        return jdbc.sql("select count(*)" + VISIBLE_AFTER).params(cursor, userId, userId, userId).query(Long.class).single()
                + jdbc.sql("select count(*) from revocations where user_id = ? and seq > ?")
                .params(userId, cursor).query(Long.class).single();
    }
}
