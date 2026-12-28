package app.mindspen.server;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import app.mindspen.server.support.IntegrationTest;
import app.mindspen.server.system.Maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Pobieranie zmian po sprzątnięciu starych tombstones: 410 cursor_expired najwyżej raz (api/README.md, rozdział 6.2). */
@SpringBootTest
class ExpiredCursorTest extends IntegrationTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        configure(r);
    }

    @Autowired
    Maintenance maintenance;

    /** Usuwa trwale nową notatkę innej osoby i czyści tombstones: `purged_seq` przeskakuje kursory pozostałych. */
    private void purgeSomeoneElsesNote(String token, String inbox) throws Exception {
        String note = uuid();
        pushOne(token, "note", note, 0, "{\"notebookId\":\"" + inbox + "\"}");
        pushOne(token, "note", note, 1, "{\"trashedAt\":\"2026-01-01T00:00:00Z\"}");
        assertThat(pushOne(token, "note", note, 2, "{\"deleted\":true}").get("status").asString()).isEqualTo("applied");
        assertThat(maintenance.run(Instant.now().plus(Duration.ofDays(91))).records()).isGreaterThanOrEqualTo(1);
    }

    private static List<String> ids(JsonNode page) {
        List<String> out = new ArrayList<>();
        page.get("records").forEach(r -> out.add(r.get("id").asString()));
        return out;
    }

    private static String members(String notebookId) {
        return "/api/v1/notebooks/" + notebookId + "/members";
    }

    private JsonNode changes(String token, String query) throws Exception {
        Response r = call(get("/api/v1/sync/changes?" + query), token, null);
        assertThat(r.status()).as(query + " → " + r.body()).isEqualTo(200);
        return r.body();
    }

    /** Pobiera wszystko od zera w paczkach; zwraca id rekordów, a końcowy kursor dopisuje do `cursors`. */
    private List<String> fetchAll(String token, int limit, String extra, List<Long> cursors) throws Exception {
        List<String> out = new ArrayList<>();
        long cursor = 0;
        JsonNode page;
        do {
            page = changes(token, "cursor=" + cursor + "&limit=" + limit + extra);
            out.addAll(ids(page));
            cursor = page.get("cursor").longValue();
        } while (page.get("hasMore").booleanValue());
        cursors.add(cursor);
        return out;
    }

    @Test
    void fullFetchAfterPurgeGivesUsableCursor() throws Exception {
        JsonNode filipReg = registerUser("Filip");
        String filip = filipReg.get("accessToken").asString();
        String filipInbox = filipReg.get("user").get("inboxNotebookId").asString();
        for (int i = 0; i < 5; i++) pushOne(filip, "note", uuid(), 0, "{\"notebookId\":\"" + filipInbox + "\"}");
        long idleCursor = changes(filip, "cursor=0").get("cursor").longValue();
        JsonNode gosia = registerUser("Gosia");
        purgeSomeoneElsesNote(gosia.get("accessToken").asString(), gosia.get("user").get("inboxNotebookId").asString());

        // Dawny kursor wygasa, ale tylko raz: kursor z pełnego pobrania działa dalej — także przy pobieraniu w paczkach
        assertThat(call(get("/api/v1/sync/changes?cursor=" + idleCursor), filip, null).status()).isEqualTo(410);
        JsonNode all = changes(filip, "cursor=0");
        assertThat(all.get("records").size()).isGreaterThan(5);
        long fresh = all.get("cursor").longValue();
        assertThat(changes(filip, "cursor=" + fresh).get("records").size()).isZero();
        for (int limit : new int[]{1, 2, all.get("records").size()}) {
            List<Long> cursors = new ArrayList<>();
            assertThat(fetchAll(filip, limit, "", cursors)).as("limit " + limit).isEqualTo(ids(all));
            assertThat(cursors).containsExactly(fresh);
        }

        // Podniesiony kursor niczego nie przeskakuje
        String later = uuid();
        pushOne(filip, "note", later, 0, "{\"notebookId\":\"" + filipInbox + "\"}");
        assertThat(ids(changes(filip, "cursor=" + fresh))).containsExactly(later);
    }

    @Test
    void onlyFetchStartedAfterLastPurgeMayContinueBelowIt() throws Exception {
        JsonNode hugoReg = registerUser("Hugo");
        String hugo = hugoReg.get("accessToken").asString();
        String hugoInbox = hugoReg.get("user").get("inboxNotebookId").asString();
        for (int i = 0; i < 3; i++) pushOne(hugo, "note", uuid(), 0, "{\"notebookId\":\"" + hugoInbox + "\"}");
        JsonNode iga = registerUser("Iga");
        String igaToken = iga.get("accessToken").asString();
        String igaInbox = iga.get("user").get("inboxNotebookId").asString();
        purgeSomeoneElsesNote(igaToken, igaInbox);

        long middle = changes(hugo, "cursor=0&limit=2").get("cursor").longValue();
        assertThat(changes(hugo, "limit=2&cursor=" + middle).get("records").size()).isEqualTo(2);

        // Inne urządzenie tej samej osoby nie zaczęło pobierania od zera — jego kursor jest po prostu stary
        String other = login("hugo@test.local", "haslo-Hugo-12345", "web").get("accessToken").asString();
        assertThat(call(get("/api/v1/sync/changes?cursor=" + middle), other, null).code()).isEqualTo("cursor_expired");
        // Pobranie samego notatnika nie liczy się jako pełne pobieranie
        changes(other, "cursor=0&limit=1&notebookId=" + hugoInbox);
        assertThat(call(get("/api/v1/sync/changes?cursor=" + middle), other, null).code()).isEqualTo("cursor_expired");

        // Sprzątanie w trakcie pobierania: klient mógł nie dostać usuniętego wpisu, więc zaczyna od nowa — i kończy
        purgeSomeoneElsesNote(igaToken, igaInbox);
        assertThat(call(get("/api/v1/sync/changes?cursor=" + middle), hugo, null).code()).isEqualTo("cursor_expired");
        List<Long> cursors = new ArrayList<>();
        assertThat(fetchAll(hugo, 2, "", cursors)).isEqualTo(ids(changes(hugo, "cursor=0")));
        assertThat(changes(hugo, "cursor=" + cursors.getFirst()).get("records").size()).isZero();
    }

    @Test
    void notebookBackfillInPagesIgnoresPurge() throws Exception {
        JsonNode jan = registerUser("Jan");
        String token = jan.get("accessToken").asString();
        String inbox = jan.get("user").get("inboxNotebookId").asString();
        String shared = uuid();
        pushOne(token, "notebook", shared, 0, "{\"name\":\"Wspólny\"}");
        for (int i = 0; i < 4; i++) pushOne(token, "note", uuid(), 0, "{\"notebookId\":\"" + shared + "\"}");
        purgeSomeoneElsesNote(token, inbox);
        String kasia = registerUser("Kasia").get("accessToken").asString();
        call(post(members(shared)), token, "{\"email\":\"kasia@test.local\",\"role\":\"viewer\"}");

        List<String> all = ids(changes(kasia, "cursor=0&notebookId=" + shared));
        assertThat(all.size()).isGreaterThanOrEqualTo(6);
        assertThat(fetchAll(kasia, 2, "&notebookId=" + shared, new ArrayList<>())).isEqualTo(all);
    }
}
