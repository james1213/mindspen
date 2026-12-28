package app.mindspen.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import app.mindspen.server.support.IntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** deploy/after-restore.sql: po cofnięciu bazy do kopii urządzenia pobierają przywrócony stan od początku. */
@SpringBootTest
class RestoreTest extends IntegrationTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        configure(r);
    }

    @Autowired
    JdbcTemplate db;

    private JsonNode changes(String token, long cursor) throws Exception {
        Response r = call(get("/api/v1/sync/changes?cursor=" + cursor), token, null);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    private String addNote(String token, String inbox, String text) throws Exception {
        String note = uuid();
        pushOne(token, "note", note, 0, "{\"notebookId\":\"" + inbox + "\"}");
        pushOne(token, "block", uuid(), 0, "{\"noteId\":\"" + note + "\",\"position\":\"a0\",\"text\":\"" + text + "\",\"marks\":[]}");
        return note;
    }

    private static List<String> ids(JsonNode changes) {
        List<String> out = new ArrayList<>();
        changes.get("records").forEach(r -> out.add(r.get("id").asString()));
        return out;
    }

    @Test
    void devicesReloadEverythingAfterRestore() throws Exception {
        JsonNode reg = registerUser("Odtwarzany");
        String token = reg.get("accessToken").asString();
        String inbox = reg.get("user").get("inboxNotebookId").asString();
        String idle = registerUser("Nieaktywny").get("accessToken").asString(); // nic nie zapisuje
        long idleCursor = changes(idle, 0).get("cursor").longValue();

        String kept = addNote(token, inbox, "Przed kopią");
        List<String> orderInBackup = ids(changes(token, 0));
        long backupSeq = db.queryForObject("select last_value from sync_seq", Long.class);

        // Po kopii powstają jeszcze zmiany, które urządzenie pobiera
        for (int i = 0; i < 5; i++) addNote(token, inbox, "Po kopii " + i);
        long deviceCursor = changes(token, 0).get("cursor").longValue();

        // Przywrócenie kopii: znikają nowsze rekordy, a licznik zmian się cofa
        db.update("delete from records where seq > ?", backupSeq);
        db.queryForObject("select setval('sync_seq', ?)", Long.class, backupSeq);
        String missed = addNote(token, inbox, "Niewidoczna bez poprawki");
        assertThat(ids(changes(token, deviceCursor))).as("bez skryptu urządzenie nie widzi nowych zmian").doesNotContain(missed);

        db.execute(Files.readString(Path.of("../deploy/after-restore.sql")));

        // Każdy stary kursor (także nieaktywnego użytkownika) wymaga pobrania od początku
        for (var device : List.of(new Device(token, deviceCursor), new Device(idle, idleCursor))) {
            Response expired = call(get("/api/v1/sync/changes?cursor=" + device.cursor()), device.token(), null);
            assertThat(expired.status()).isEqualTo(410);
            assertThat(expired.code()).isEqualTo("cursor_expired");
            // …ale tylko raz: nowy kursor działa dalej
            long fresh = changes(device.token(), 0).get("cursor").longValue();
            assertThat(changes(device.token(), fresh).get("records").size()).isZero();
        }

        JsonNode all = changes(token, 0);
        assertThat(ids(all)).startsWith(orderInBackup.toArray(String[]::new)).contains(kept, missed);
        assertThat(all.toString()).doesNotContain("Po kopii");

        // Kolejne zmiany są normalnie widoczne
        String later = addNote(token, inbox, "Po przywróceniu");
        assertThat(ids(changes(token, all.get("cursor").longValue()))).contains(later).doesNotContain(kept);

        // Drugie przywrócenie działa tak samo
        long cursor = changes(token, 0).get("cursor").longValue();
        db.execute(Files.readString(Path.of("../deploy/after-restore.sql")));
        assertThat(call(get("/api/v1/sync/changes?cursor=" + cursor), token, null).status()).isEqualTo(410);
        assertThat(ids(changes(token, 0))).contains(kept, missed, later);
    }

    private record Device(String token, long cursor) {
    }
}
