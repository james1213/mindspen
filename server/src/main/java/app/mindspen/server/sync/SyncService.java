package app.mindspen.server.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import app.mindspen.server.error.ApiException;
import app.mindspen.server.security.Caller;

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
    /** Jedna migawka dla wszystkich zapytań: inaczej kursor mógłby przeskoczyć niezatwierdzone jeszcze zmiany. */
    private final TransactionTemplate snapshot;

    public SyncService(SyncEngine engine, JdbcRecordStore store, JdbcClient jdbc, PlatformTransactionManager transactions) {
        this.engine = engine;
        this.jdbc = jdbc;
        this.store = store;
        this.snapshot = new TransactionTemplate(transactions);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshot.setReadOnly(true);
    }

    @Transactional
    public ArrayNode push(UUID userId, List<SyncEngine.Change> changes) {
        return engine.push(userId, changes);
    }

    /** Paczka zmian i `purged_seq` z tej samej migawki. */
    private record Page(ObjectNode response, long purged) {
    }

    /**
     * Rekordy i wpisy utraty dostępu po kursorze.
     * `countRemaining` — policz też, ile zmian zostało po tej paczce (do paska postępu; wystarczy w pierwszym żądaniu).
     */
    public ObjectNode changes(Caller caller, long cursor, int limit, UUID notebookId, boolean countRemaining) {
        Page page = snapshot.execute(tx -> readChanges(caller, cursor, limit, notebookId, countRemaining));
        // Początek pobierania od zera: kolejne kursory tej sesji mogą być niższe niż purged_seq i nie są przeterminowane.
        // Zapis po migawce, a przed odpowiedzią — klient nie zna kursora kolejnej paczki, dopóki się nie uda.
        if (cursor == 0 && notebookId == null && page.response().get("hasMore").booleanValue()
                && page.response().get("cursor").longValue() < page.purged()) {
            jdbc.sql("update sessions set full_sync_purged_seq = ? where id = ?")
                    .params(page.purged(), caller.sessionId()).update();
        }
        return page.response();
    }

    /**
     * Czy klient mógł nie dostać usuniętych już tombstones. Nie dotyczy pobierania jednego notatnika: ono zawsze
     * zaczyna się od zera, a usunięcia w jego trakcie klient dostaje w zwykłym pobieraniu.
     * Nie dotyczy też pobierania od zera, które ta sesja zaczęła po ostatnim sprzątaniu.
     */
    private boolean isExpired(UUID sessionId, long cursor, UUID notebookId, long purged) {
        if (notebookId != null || cursor == 0 || cursor >= purged) return false;
        return jdbc.sql("select count(*) from sessions where id = ? and full_sync_purged_seq = ?")
                .params(sessionId, purged).query(Long.class).single() == 0;
    }

    private Page readChanges(Caller caller, long cursor, int limit, UUID notebookId, boolean countRemaining) {
        UUID userId = caller.userId();
        long purged = jdbc.sql("select purged_seq from sync_state where id = 1").query(Long.class).single();
        if (isExpired(caller.sessionId(), cursor, notebookId, purged)) {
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
        boolean hasMore = i < records.size() || j < revoked.size();
        // Klient ma już wszystko z tej migawki, a przyszłe zmiany dostaną seq > purged. Bez podniesienia kursora ktoś,
        // kto dawno nic nie zmieniał, przy każdej synchronizacji dostawałby 410 i pobierał wszystko od nowa.
        if (notebookId == null && !hasMore) last = Math.max(last, purged);
        ObjectNode response = F.objectNode();
        response.set("records", outRecords);
        response.set("revoked", outRevoked);
        response.put("cursor", last);
        response.put("hasMore", hasMore);
        if (countRemaining) response.put("remaining", hasMore ? countAfter(userId, last, notebookId) : 0);
        return new Page(response, purged);
    }

    /** Ile rekordów i wpisów utraty dostępu jest po kursorze (te same warunki co w {@link #readChanges}). */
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
