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
                or (r.entity = 'notebookMember' and r.member_user_id = ?)
            """;
    /** Dalszy ciąg dla urządzeń, które znają udostępnione notatki (użytkownik 2 razy): notatka z treścią i własny noteMember. */
    private static final String SHARED_NOTES = """
                or (r.entity in ('note', 'block', 'attachment') and coalesce(r.note_id, r.id) in (
                    select nm.note_id from records nm where nm.entity = 'noteMember' and nm.member_user_id = ? and not nm.deleted))
                or (r.entity = 'noteMember' and r.member_user_id = ?))
            """;
    /** Dla starszych: rekordów noteMember nie dostają, także z własnych notatników. */
    private static final String NO_SHARED_NOTES = """
                ) and r.entity <> 'noteMember'
            """;

    private final SyncEngine engine;
    private final JdbcRecordStore store;
    private final JdbcClient jdbc;
    /** Jedna migawka dla wszystkich zapytań: inaczej kursor mógłby przeskoczyć niezatwierdzone jeszcze zmiany. */
    private final TransactionTemplate snapshot;
    private final TransactionTemplate writes;

    public SyncService(SyncEngine engine, JdbcRecordStore store, JdbcClient jdbc, PlatformTransactionManager transactions) {
        this.engine = engine;
        this.jdbc = jdbc;
        this.store = store;
        this.writes = new TransactionTemplate(transactions);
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
     * `noteSharing` — urządzenie zna udostępnione notatki (starsze wersje aplikacji ich nie dostają).
     */
    public ObjectNode changes(Caller caller, long cursor, int limit, UUID notebookId, boolean countRemaining, boolean noteSharing) {
        if (noteSharing) enableNoteSharing(caller, cursor == 0 && notebookId == null);
        Page page = snapshot.execute(tx -> readChanges(caller, cursor, limit, notebookId, countRemaining, noteSharing));
        // Początek pobierania od zera: kolejne kursory tej sesji mogą być niższe niż purged_seq i nie są przeterminowane.
        // Zapis po migawce, a przed odpowiedzią — klient nie zna kursora kolejnej paczki, dopóki się nie uda.
        if (cursor == 0 && notebookId == null && page.response().get("hasMore").booleanValue()
                && page.response().get("cursor").longValue() < page.purged()) {
            jdbc.sql("update sessions set full_sync_purged_seq = ? where id = ?")
                    .params(page.purged(), caller.sessionId()).update();
        }
        return page.response();
    }

    /** Pierwsze żądanie po aktualizacji aplikacji: udostępnienia sprzed niej są przed kursorem, więc dostają nowy seq. */
    private void enableNoteSharing(Caller caller, boolean fromStart) {
        boolean known = jdbc.sql("select note_sharing from sessions where id = ?").param(caller.sessionId()).query(Boolean.class).single();
        if (known) return;
        writes.executeWithoutResult(tx -> {
            store.lockForWrite();
            if (!fromStart) store.resendNoteSharing(caller.userId());
            jdbc.sql("update sessions set note_sharing = true where id = ?").param(caller.sessionId()).update();
        });
    }

    private static String visibleAfter(boolean noteSharing) {
        return VISIBLE_AFTER + (noteSharing ? SHARED_NOTES : NO_SHARED_NOTES);
    }

    private static List<Object> visibleParams(long cursor, UUID userId, boolean noteSharing) {
        List<Object> params = new ArrayList<>(List.of(cursor, userId, userId, userId));
        if (noteSharing) params.addAll(List.of(userId, userId));
        return params;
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

    private Page readChanges(Caller caller, long cursor, int limit, UUID notebookId, boolean countRemaining, boolean noteSharing) {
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
            records = jdbc.sql("select * from records where scope_notebook_id = ? and seq > ?" + hidden(noteSharing) + " order by seq limit ?")
                    .params(notebookId, cursor, limit + 1)
                    .query(store::map)
                    .list();
        } else {
            List<Object> params = visibleParams(cursor, userId, noteSharing);
            params.add(limit + 1);
            records = jdbc.sql("select r.*" + visibleAfter(noteSharing) + " order by r.seq limit ?")
                    .params(params)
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
        if (countRemaining) response.put("remaining", hasMore ? countAfter(userId, last, notebookId, noteSharing) : 0);
        return new Page(response, purged);
    }

    private static String hidden(boolean noteSharing) {
        return noteSharing ? "" : " and entity <> 'noteMember'";
    }

    /** Ile rekordów i wpisów utraty dostępu jest po kursorze (te same warunki co w {@link #readChanges}). */
    private long countAfter(UUID userId, long cursor, UUID notebookId, boolean noteSharing) {
        if (notebookId != null) {
            return jdbc.sql("select count(*) from records where scope_notebook_id = ? and seq > ?" + hidden(noteSharing))
                    .params(notebookId, cursor).query(Long.class).single();
        }
        return jdbc.sql("select count(*)" + visibleAfter(noteSharing)).params(visibleParams(cursor, userId, noteSharing)).query(Long.class).single()
                + jdbc.sql("select count(*) from revocations where user_id = ? and seq > ?")
                .params(userId, cursor).query(Long.class).single();
    }
}
