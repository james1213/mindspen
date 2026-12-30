package app.mindspen.server;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import app.mindspen.server.support.IntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Udostępnianie pojedynczej notatki: kto co widzi i może, odebranie dostępu, starsze wersje aplikacji. */
@SpringBootTest
class NoteSharingTest extends IntegrationTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        configure(r);
    }

    private record User(String name, String id, String token, String inbox) {
        String email() {
            return name.toLowerCase() + "@test.local";
        }
    }

    private User register(String name) throws Exception {
        JsonNode r = registerUser(name);
        return new User(name, r.get("user").get("id").asString(), r.get("accessToken").asString(),
                r.get("user").get("inboxNotebookId").asString());
    }

    private String note(User u, String notebook, String text) throws Exception {
        String id = uuid();
        applied(pushOne(u.token, "note", id, 0, "{\"notebookId\":\"%s\",\"title\":\"%s\"}".formatted(notebook, text)));
        applied(pushOne(u.token, "block", uuid(), 0, "{\"noteId\":\"%s\",\"position\":\"a0\",\"text\":\"%s\",\"marks\":[]}".formatted(id, text)));
        return id;
    }

    private static void applied(JsonNode r) {
        assertThat(r.get("status").asString()).as(r.toString()).isEqualTo("applied");
    }

    private Response share(User owner, String note, User with, String role) throws Exception {
        return call(post("/api/v1/notes/" + note + "/members"), owner.token, "{\"email\":\"%s\",\"role\":\"%s\"}".formatted(with.email(), role));
    }

    private JsonNode pull(User u, long cursor, boolean noteSharing) throws Exception {
        return call(get("/api/v1/sync/changes?limit=1000&countRemaining=true&cursor=" + cursor + (noteSharing ? "&noteSharing=true" : "")),
                u.token, null).body();
    }

    private static long cursor(JsonNode page) {
        return page.get("cursor").longValue();
    }

    /** Rekordy z paczki: „encja” albo „-encja” dla usuniętych. */
    private static List<String> kinds(JsonNode page) {
        List<String> out = new ArrayList<>();
        for (JsonNode r : page.get("records")) out.add((r.get("deleted").booleanValue() ? "-" : "") + r.get("entity").asString());
        return out;
    }

    @Test
    void sharingChangingAndTakingBack() throws Exception {
        User anna = register("Anna");
        User bartek = register("Bartek");
        User celina = register("Celina");
        String note = note(anna, anna.inbox, "Przepis");
        note(anna, anna.inbox, "Prywatne");
        byte[] photo = "zdjęcie".getBytes();
        String sha = SharingAndFilesTest.sha256(photo);
        call(put("/api/v1/blobs/" + sha), anna.token, photo);
        applied(pushOne(anna.token, "attachment", uuid(), 0, """
                {"noteId":"%s","sha256":"%s","mimeType":"image/jpeg","fileName":"ciasto.jpg","size":%d}""".formatted(note, sha, photo.length)));
        long before = cursor(pull(bartek, 0, true));
        long annaBefore = cursor(pull(anna, 0, true));

        assertThat(share(bartek, note, celina, "viewer").status()).isEqualTo(403);
        assertThat(call(get("/api/v1/notes/" + note + "/members"), bartek.token, null).status()).isEqualTo(403);
        assertThat(share(anna, uuid(), bartek, "viewer").status()).isEqualTo(404);
        assertThat(share(anna, note, bartek, "viewer").status()).isEqualTo(201);
        assertThat(share(anna, note, bartek, "viewer").code()).isEqualTo("member_exists");
        assertThat(share(anna, note, anna, "viewer").code()).isEqualTo("member_exists");

        // Bartek dostaje notatkę w zwykłym pull — i nic więcej ze Skrzynki Anny
        JsonNode got = pull(bartek, before, true);
        assertThat(kinds(got)).containsExactlyInAnyOrder("noteMember", "note", "block", "attachment");
        assertThat(got.toString()).contains("Przepis").contains("\"ownerName\":\"Anna\"").doesNotContain("Prywatne").doesNotContain("Skrzynka");
        assertThat(call(get("/api/v1/blobs/" + sha), bartek.token, null).status()).isEqualTo(200);
        assertThat(call(get("/api/v1/blobs/" + sha), celina.token, null).status()).isEqualTo(404);
        // Drugie urządzenie Anny dowiaduje się, że notatka jest udostępniona
        assertThat(kinds(pull(anna, annaBefore, true))).contains("noteMember");

        String line = "{\"noteId\":\"%s\",\"position\":\"a1\",\"text\":\"Dopisek\",\"marks\":[]}".formatted(note);
        assertThat(pushOne(bartek.token, "block", uuid(), 0, line).get("reason").asString()).isEqualTo("forbidden");
        assertThat(call(patch("/api/v1/notes/" + note + "/members/" + bartek.id), bartek.token, "{\"role\":\"editor\"}").status()).isEqualTo(403);
        assertThat(call(patch("/api/v1/notes/" + note + "/members/" + bartek.id), anna.token, "{\"role\":\"owner\"}").status()).isEqualTo(400);
        assertThat(call(patch("/api/v1/notes/" + note + "/members/" + bartek.id), anna.token, "{\"role\":\"editor\"}").body().get("role").asString())
                .isEqualTo("editor");
        applied(pushOne(bartek.token, "block", uuid(), 0, line));

        Response list = call(get("/api/v1/notes/" + note + "/members"), bartek.token, null);
        assertThat(list.body().size()).isEqualTo(2);
        assertThat(list.body().get(0).get("role").asString()).isEqualTo("owner");
        assertThat(list.body().get(0).get("displayName").asString()).isEqualTo("Anna");

        // Odebranie dostępu: Bartek dostaje swój usunięty noteMember, a zmian notatki już nie
        long cursor = cursor(pull(bartek, 0, true));
        assertThat(call(delete("/api/v1/notes/" + note + "/members/" + bartek.id), anna.token, null).status()).isEqualTo(204);
        applied(pushOne(anna.token, "note", note, version(anna, note), "{\"title\":\"Tajny przepis\"}"));
        assertThat(kinds(pull(bartek, cursor, true))).containsExactly("-noteMember");
        assertThat(call(get("/api/v1/blobs/" + sha), bartek.token, null).status()).isEqualTo(404);
        assertThat(pushOne(bartek.token, "block", uuid(), 0, line).get("reason").asString()).isEqualTo("forbidden");

        // Ponowne udostępnienie: cała treść jeszcze raz; Bartek może sam zrezygnować
        cursor = cursor(pull(bartek, 0, true));
        assertThat(share(anna, note, bartek, "viewer").status()).isEqualTo(201);
        assertThat(kinds(pull(bartek, cursor, true))).contains("noteMember", "note", "block", "attachment");
        assertThat(call(delete("/api/v1/notes/" + note + "/members/" + bartek.id), bartek.token, null).status()).isEqualTo(204);
        assertThat(kinds(pull(bartek, 0, true))).doesNotContain("note");
    }

    private long version(User u, String note) throws Exception {
        for (JsonNode r : pull(u, 0, true).get("records")) if (r.get("id").asString().equals(note)) return r.get("version").longValue();
        throw new AssertionError("brak notatki");
    }

    @Test
    void olderAppsNeverSeeSharedNotesAndCatchUpAfterUpdate() throws Exception {
        User anna = register("Ania");
        User bartek = register("Bartosz");
        long bartekCursor = cursor(pull(bartek, 0, false));
        long annaCursor = cursor(pull(anna, 0, false));
        String note = note(anna, anna.inbox, "Lista");
        share(anna, note, bartek, "editor");

        // Stara wersja: Bartek nie dostaje nic, Anna — swoją notatkę, ale bez nieznanego rekordu noteMember
        JsonNode old = pull(bartek, bartekCursor, false);
        assertThat(kinds(old)).isEmpty();
        assertThat(old.get("remaining").longValue()).isZero();
        assertThat(kinds(pull(anna, annaCursor, false))).containsExactlyInAnyOrder("note", "block");
        assertThat(kinds(call(get("/api/v1/sync/changes?cursor=0&notebookId=" + anna.inbox), anna.token, null).body())).doesNotContain("noteMember");
        // Kursory starych wersji poszły dalej niż udostępnienie
        note(anna, anna.inbox, "Coś później");
        note(bartek, bartek.inbox, "Moje");
        bartekCursor = cursor(pull(bartek, bartekCursor, false));
        annaCursor = cursor(pull(anna, annaCursor, false));

        // Ta sama sesja po aktualizacji aplikacji: zaległe udostępnienie przychodzi samo, i to raz
        JsonNode caughtUp = pull(bartek, bartekCursor, true);
        assertThat(kinds(caughtUp)).containsExactlyInAnyOrder("noteMember", "note", "block");
        assertThat(kinds(pull(bartek, cursor(caughtUp), true))).isEmpty();
        assertThat(kinds(pull(anna, annaCursor, true))).contains("noteMember");
    }

    @Test
    void noteAccessIsIndependentOfTheNotebook() throws Exception {
        User anna = register("Hania");
        User bartek = register("Borys");
        String family = uuid();
        applied(pushOne(anna.token, "notebook", family, 0, "{\"name\":\"Rodzina\"}"));
        String note = note(anna, family, "Wakacje");
        String other = note(anna, family, "Rachunki");
        share(anna, note, bartek, "viewer");
        assertThat(call(post("/api/v1/notebooks/" + family + "/members"), anna.token,
                "{\"email\":\"%s\",\"role\":\"editor\"}".formatted(bartek.email())).status()).isEqualTo(201);
        // W notatniku Bartek jest edytorem, więc może zmieniać także tę notatkę
        applied(pushOne(bartek.token, "note", note, 1, "{\"pinned\":true}"));

        // Usunięty z notatnika: traci resztę, a udostępnioną notatkę dostaje jeszcze raz — po usunięciu członkostwa
        long cursor = cursor(pull(bartek, 0, true));
        assertThat(call(delete("/api/v1/notebooks/" + family + "/members/" + bartek.id), anna.token, null).status()).isEqualTo(204);
        JsonNode page = pull(bartek, cursor, true);
        assertThat(kinds(page).getFirst()).isEqualTo("-notebookMember");
        assertThat(kinds(page).subList(1, kinds(page).size())).containsExactlyInAnyOrder("noteMember", "note", "block");
        assertThat(page.toString()).contains("Wakacje").doesNotContain(other);

        // Przeniesienie do Skrzynki Anny nie odbiera dostępu do samej notatki
        cursor = cursor(page);
        applied(pushOne(anna.token, "note", note, 2, "{\"notebookId\":\"%s\"}".formatted(anna.inbox)));
        page = pull(bartek, cursor, true);
        assertThat(kinds(page)).contains("note", "block", "noteMember");
        assertThat(page.get("revoked").size()).isZero();

        // Trwałe usunięcie notatki i „usuń wszystkie dane” kończą dostęp
        String second = note(anna, anna.inbox, "Druga");
        share(anna, second, bartek, "viewer");
        cursor = cursor(pull(bartek, 0, true));
        applied(pushOne(anna.token, "note", second, 1, "{\"trashedAt\":\"2026-12-01T00:00:00Z\",\"deleted\":true}"));
        assertThat(kinds(pull(bartek, cursor, true))).containsExactly("-noteMember");
        cursor = cursor(pull(bartek, 0, true));
        assertThat(call(post("/api/v1/me/erase"), anna.token, "{\"password\":\"haslo-Hania-12345\"}").status()).isEqualTo(204);
        assertThat(kinds(pull(bartek, cursor, true))).containsExactly("-noteMember");
    }
}
