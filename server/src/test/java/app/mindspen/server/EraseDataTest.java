package app.mindspen.server;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import app.mindspen.server.support.IntegrationTest;
import app.mindspen.server.sync.DerivedIds;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Usunięcie wszystkich danych użytkownika: co znika, co zostaje i co widzą inni. */
@SpringBootTest
class EraseDataTest extends IntegrationTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        configure(r);
    }

    @Autowired
    JdbcClient jdbc;

    private record User(String name, String token, String inbox) {
    }

    private User register(String name) throws Exception {
        JsonNode r = registerUser(name);
        return new User(name, r.get("accessToken").asString(), r.get("user").get("inboxNotebookId").asString());
    }

    private void applied(User u, String entity, String id, String patch) throws Exception {
        JsonNode r = pushOne(u.token, entity, id, 0, patch);
        assertThat(r.get("status").asString()).as(r.toString()).isEqualTo("applied");
    }

    private String note(User u, String notebook, String text) throws Exception {
        String id = uuid();
        applied(u, "note", id, "{\"notebookId\":\"%s\",\"title\":\"%s\"}".formatted(notebook, text));
        applied(u, "block", uuid(), "{\"noteId\":\"%s\",\"position\":\"a0\",\"text\":\"%s\",\"marks\":[]}".formatted(id, text));
        return id;
    }

    private String notebook(User u, String name) throws Exception {
        String id = uuid();
        applied(u, "notebook", id, "{\"name\":\"%s\"}".formatted(name));
        return id;
    }

    private void share(User owner, String notebook, User with) throws Exception {
        assertThat(call(post("/api/v1/notebooks/" + notebook + "/members"), owner.token,
                "{\"email\":\"%s@test.local\",\"role\":\"editor\"}".formatted(with.name.toLowerCase())).status()).isEqualTo(201);
    }

    private void tag(User u, String note, String name) throws Exception {
        String tag = uuid();
        applied(u, "tag", tag, "{\"name\":\"%s\"}".formatted(name));
        applied(u, "noteTag", DerivedIds.noteTag(java.util.UUID.fromString(note), java.util.UUID.fromString(tag)).toString(),
                "{\"noteId\":\"%s\",\"tagId\":\"%s\"}".formatted(note, tag));
    }

    private Response erase(User u, String password) throws Exception {
        return call(post("/api/v1/me/erase"), u.token, "{\"password\":\"%s\"}".formatted(password));
    }

    private JsonNode changes(User u, long cursor) throws Exception {
        return call(get("/api/v1/sync/changes?limit=1000&cursor=" + cursor), u.token, null).body();
    }

    /** Żywe rekordy widoczne przy pobieraniu od zera: „encja:tytuł albo nazwa”. */
    private List<String> live(User u) throws Exception {
        List<String> out = new ArrayList<>();
        for (JsonNode r : changes(u, 0).get("records")) {
            if (r.get("deleted").booleanValue()) continue;
            String entity = r.get("entity").asString();
            if (List.of("notebook", "note", "tag").contains(entity)) {
                out.add(entity + ":" + r.path(entity.equals("note") ? "title" : "name").asString());
            }
        }
        return out;
    }

    private long inDatabase(String text) {
        return jdbc.sql("select (select count(*) from records where data::text like ?) + (select count(*) from processed_ops where result::text like ?)")
                .params("%" + text + "%", "%" + text + "%").query(Long.class).single();
    }

    @Test
    void erasesOnlyWhatBelongsToTheUser() throws Exception {
        User anna = register("Anna");
        User bartek = register("Bartek");

        String inboxNote = note(anna, anna.inbox, "Sekret w Skrzynce");
        applied(anna, "attachment", uuid(), """
                {"noteId":"%s","sha256":"%s","mimeType":"image/jpeg","fileName":"sekret.jpg","size":5}"""
                .formatted(inboxNote, "a".repeat(64)));
        String trashed = note(anna, anna.inbox, "Sekret z kosza");
        pushOne(anna.token, "note", trashed, 1, "{\"trashedAt\":\"2026-12-01T00:00:00Z\"}");
        String gone = note(anna, anna.inbox, "Sekret usuniety wczesniej");
        pushOne(anna.token, "note", gone, 1, "{\"trashedAt\":\"2026-12-01T00:00:00Z\",\"deleted\":true}");
        tag(anna, inboxNote, "Sekret tag");
        String family = notebook(anna, "Sekret rodzinny");
        note(anna, family, "Sekret w rodzinnym");
        share(anna, family, bartek);

        // Rzeczy Bartka: notatka we wspólnym notatniku Anny (znika z nim), własny notatnik udostępniony Annie (zostaje)
        String inFamily = note(bartek, family, "Bartka w rodzinnym");
        tag(bartek, inFamily, "Bartka tag");
        String his = notebook(bartek, "Bartka notatnik");
        note(bartek, his, "Bartka notatka");
        share(bartek, his, anna);
        note(anna, his, "Anny u Bartka");
        note(bartek, bartek.inbox, "Bartka w Skrzynce");

        long annaCursor = changes(anna, 0).get("cursor").longValue();
        long bartekCursor = changes(bartek, 0).get("cursor").longValue();

        // Złe hasło niczego nie zmienia
        Response wrong = erase(anna, "nie-to-haslo-123");
        assertThat(wrong.status()).isEqualTo(400);
        assertThat(wrong.code()).isEqualTo("validation_failed");
        assertThat(changes(anna, annaCursor).get("records").size()).isZero();

        assertThat(erase(anna, "haslo-Anna-12345").status()).isEqualTo(204);

        assertThat(live(anna)).containsExactlyInAnyOrder("notebook:Skrzynka", "notebook:Bartka notatnik", "note:Bartka notatka",
                "note:Anny u Bartka");
        assertThat(live(bartek)).containsExactlyInAnyOrder("notebook:Skrzynka", "notebook:Bartka notatnik", "note:Bartka notatka",
                "note:Anny u Bartka", "note:Bartka w Skrzynce", "tag:Bartka tag");
        // Treść znika z bazy serwera od razu, także z rekordów usuniętych wcześniej i z zapamiętanych wyników
        assertThat(inDatabase("Sekret")).isZero();
        assertThat(inDatabase("sekret.jpg")).isZero();

        // Inne urządzenie Anny: usunięcia przychodzą w zwykłym pull, członkostwo na końcu
        JsonNode delta = changes(anna, annaCursor).get("records");
        List<String> order = new ArrayList<>();
        for (JsonNode r : delta) {
            assertThat(r.get("deleted").booleanValue()).as(r.toString()).isTrue();
            order.add(r.get("entity").asString());
        }
        assertThat(order).contains("note", "block", "attachment", "tag", "noteTag", "notebookMember");
        assertThat(order.lastIndexOf("note")).isLessThan(order.indexOf("block"));
        assertThat(order.getLast()).isEqualTo("notebookMember");
        // Bartek traci dostęp do notatnika Anny
        JsonNode his2 = changes(bartek, bartekCursor).get("records");
        assertThat(his2.toString()).contains("notebookMember").contains(family);

        // Konto działa dalej
        note(anna, anna.inbox, "Nowy początek");
        assertThat(live(anna)).contains("note:Nowy początek");
        // Notatka utworzona offline w usuniętym notatniku jest odrzucana — klient przeniesie ją do Skrzynki
        assertThat(pushOne(anna.token, "note", uuid(), 0, "{\"notebookId\":\"" + family + "\"}").get("reason").asString())
                .isEqualTo("parent_deleted");
    }

    @Test
    void thousandsOfNotesInOneTransaction() throws Exception {
        User u = register("Celina");
        jdbc.sql("""
                insert into records (entity, id, data, version, seq, created_at, created_by, updated_at, updated_by, deleted, scope_notebook_id)
                select 'note', gen_random_uuid(), jsonb_build_object('notebookId', ?::text, 'title', 'Duzo ' || n, 'pinned', false,
                       'trashedAt', null, 'editedAt', '2026-12-01T00:00:00Z'), 1, nextval('sync_seq'), now(), m.member_user_id, now(),
                       m.member_user_id, false, m.scope_notebook_id
                from generate_series(1, 5000) n, records m where m.entity = 'notebookMember' and m.scope_notebook_id = ?::uuid
                """).params(u.inbox, u.inbox).update();
        jdbc.sql("""
                insert into records (entity, id, data, version, content_version, seq, created_at, created_by, updated_at, updated_by, deleted,
                                     scope_notebook_id, note_id, position)
                select 'block', gen_random_uuid(), jsonb_build_object('noteId', r.id, 'position', 'a' || k, 'type', 'paragraph', 'text', 'Duzo',
                       'marks', '[]'::jsonb), 1, 1, nextval('sync_seq'), now(), r.created_by, now(), r.created_by, false,
                       r.scope_notebook_id, r.id, 'a' || k
                from records r, generate_series(1, 10) k where r.entity = 'note' and r.scope_notebook_id = ?::uuid
                """).param(u.inbox).update();
        long start = System.nanoTime();
        assertThat(erase(u, "haslo-Celina-12345").status()).isEqualTo(204);
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println("CZAS usuniecia 55 000 rekordow: " + ms + " ms");
        assertThat(live(u)).containsExactly("notebook:Skrzynka");
        assertThat(inDatabase("Duzo")).isZero();
        assertThat(ms).isLessThan(30_000);
    }
}
