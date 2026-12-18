package app.mindspen.server;

import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import app.mindspen.server.support.IntegrationTest;
import app.mindspen.server.system.Maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Udostępnianie notatników, pliki, utrata dostępu po przeniesieniu notatki, sprzątanie. */
@SpringBootTest
class SharingAndFilesTest extends IntegrationTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        configure(r);
    }

    @Autowired
    Maintenance maintenance;

    static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    static String members(String notebookId) {
        return "/api/v1/notebooks/" + notebookId + "/members";
    }

    @Test
    void familyNotebookSharing() throws Exception {
        JsonNode anna = login(ADMIN_EMAIL, ADMIN_PASSWORD, "android");
        String annaToken = anna.get("accessToken").asString();
        String annaInbox = anna.get("user").get("inboxNotebookId").asString();
        JsonNode bartekReg = registerUser("Bartek");
        String bartek = bartekReg.get("accessToken").asString();
        String bartekId = bartekReg.get("user").get("id").asString();

        // Anna tworzy notatnik „Rodzina” z notatką
        String family = uuid();
        assertThat(pushOne(annaToken, "notebook", family, 0, "{\"name\":\"Rodzina\"}").get("status").asString()).isEqualTo("applied");
        String note = uuid();
        pushOne(annaToken, "note", note, 0, "{\"notebookId\":\"" + family + "\"}");
        pushOne(annaToken, "block", uuid(), 0, "{\"noteId\":\"" + note + "\",\"position\":\"a0\",\"text\":\"Zakupy\",\"marks\":[]}");

        long bartekCursor = call(get("/api/v1/sync/changes"), bartek, null).body().get("cursor").longValue();

        // Bartek nie widzi i nie może dodawać członków, zanim dostanie dostęp
        assertThat(call(get(members(family)), bartek, null).status()).isEqualTo(403);

        // Anna udostępnia notatnik Bartkowi
        Response added = call(post(members(family)), annaToken, "{\"email\":\"BARTEK@test.local\",\"role\":\"editor\"}");
        assertThat(added.status()).as(added.body().toString()).isEqualTo(201);
        assertThat(added.body().get("role").asString()).isEqualTo("editor");
        assertThat(call(post(members(family)), annaToken, "{\"email\":\"bartek@test.local\",\"role\":\"viewer\"}").code())
                .isEqualTo("member_exists");
        assertThat(call(post(members(family)), annaToken, "{\"email\":\"nikt@test.local\",\"role\":\"viewer\"}").status())
                .isEqualTo(404);
        assertThat(call(post(members(annaInbox)), annaToken, "{\"email\":\"bartek@test.local\",\"role\":\"viewer\"}").status())
                .isEqualTo(403);
        assertThat(call(post(members(family)), annaToken, "{\"email\":\"bartek@test.local\",\"role\":\"owner\"}").code())
                .isEqualTo("validation_failed");

        // Bartek dostaje swoje członkostwo w zwykłym pull, a resztę notatnika pobiera „backfillem”
        JsonNode delta = call(get("/api/v1/sync/changes?cursor=" + bartekCursor), bartek, null).body().get("records");
        assertThat(delta.toString()).contains("notebookMember").contains(family);
        JsonNode backfill = call(get("/api/v1/sync/changes?cursor=0&notebookId=" + family), bartek, null).body().get("records");
        assertThat(backfill.toString()).contains("Rodzina").contains("Zakupy");

        Response list = call(get(members(family)), bartek, null);
        assertThat(list.body().size()).isEqualTo(2);
        assertThat(list.body().get(0).get("role").asString()).isEqualTo("owner");
        assertThat(list.body().get(1).get("email").asString()).isEqualTo("bartek@test.local");
        assertThat(call(post(members(family)), bartek, "{\"email\":\"admin@test.local\",\"role\":\"viewer\"}").status())
                .isEqualTo(403);

        // Bartek jako editor może dopisać blok; jako viewer — już nie
        assertThat(pushOne(bartek, "block", uuid(), 0,
                "{\"noteId\":\"" + note + "\",\"position\":\"a1\",\"text\":\"Mleko\",\"marks\":[]}").get("status").asString())
                .isEqualTo("applied");
        Response demoted = call(patch(members(family) + "/" + bartekId), annaToken, "{\"role\":\"viewer\"}");
        assertThat(demoted.body().get("role").asString()).isEqualTo("viewer");
        assertThat(pushOne(bartek, "block", uuid(), 0,
                "{\"noteId\":\"" + note + "\",\"position\":\"a2\",\"text\":\"Chleb\",\"marks\":[]}").get("reason").asString())
                .isEqualTo("forbidden");

        // Przeniesienie notatki do Skrzynki Anny: Bartek dostaje listę revoked
        long beforeMove = call(get("/api/v1/sync/changes"), bartek, null).body().get("cursor").longValue();
        pushOne(annaToken, "note", note, 1, "{\"notebookId\":\"" + annaInbox + "\"}");
        JsonNode afterMove = call(get("/api/v1/sync/changes?cursor=" + beforeMove), bartek, null).body();
        // Licznik pozostałych zmian obejmuje też wpisy utraty dostępu
        JsonNode firstOnly = call(get("/api/v1/sync/changes?limit=1&countRemaining=true&cursor=" + beforeMove), bartek, null).body();
        assertThat(firstOnly.get("remaining").longValue())
                .isEqualTo(afterMove.get("records").size() + afterMove.get("revoked").size() - 1);
        assertThat(afterMove.get("records").size()).isZero();
        assertThat(afterMove.get("revoked").size()).isEqualTo(3); // notatka + 2 bloki
        assertThat(afterMove.get("revoked").get(0).get("id").asString()).isEqualTo(note);
        assertThat(afterMove.get("cursor").longValue()).isGreaterThan(beforeMove);

        // Właściciel nie może odejść; Bartek może opuścić notatnik
        assertThat(call(delete(members(family) + "/" + anna.get("user").get("id").asString()), annaToken, null).status())
                .isEqualTo(403);
        assertThat(call(delete(members(family) + "/" + bartekId), bartek, null).status()).isEqualTo(204);
        JsonNode gone = call(get("/api/v1/sync/changes?cursor=" + afterMove.get("cursor").longValue()), bartek, null)
                .body().get("records");
        assertThat(gone.size()).isEqualTo(1);
        assertThat(gone.get(0).get("entity").asString()).isEqualTo("notebookMember");
        assertThat(gone.get(0).get("deleted").booleanValue()).isTrue();

        // Ponowne zaproszenie przywraca to samo członkostwo
        assertThat(call(post(members(family)), annaToken, "{\"email\":\"bartek@test.local\",\"role\":\"viewer\"}").status())
                .isEqualTo(201);

        // Anna przekazuje notatnik Bartkowi: on zostaje właścicielem, ona edytorem
        String annaId = anna.get("user").get("id").asString();
        Response transferred = call(patch(members(family) + "/" + bartekId), annaToken, "{\"role\":\"owner\"}");
        assertThat(transferred.status()).as(transferred.body().toString()).isEqualTo(200);
        assertThat(transferred.body().get("role").asString()).isEqualTo("owner");
        JsonNode after = call(get(members(family)), bartek, null).body();
        assertThat(after.get(0).get("userId").asString()).isEqualTo(bartekId);
        assertThat(after.get(1).get("role").asString()).isEqualTo("editor");
        JsonNode notebook = null;
        for (JsonNode r : call(get("/api/v1/sync/changes?cursor=0&notebookId=" + family), bartek, null).body().get("records")) {
            if (r.get("entity").asString().equals("notebook")) notebook = r;
        }
        assertThat(notebook).isNotNull();
        assertThat(notebook.get("ownerId").asString()).isEqualTo(bartekId);
        // Anna nie jest już właścicielką: nie może zmieniać ról, za to może opuścić notatnik
        assertThat(call(patch(members(family) + "/" + bartekId), annaToken, "{\"role\":\"viewer\"}").status())
                .isEqualTo(403);
        assertThat(call(delete(members(family) + "/" + annaId), annaToken, null).status()).isEqualTo(204);
    }

    @Test
    void filesAreDeduplicatedAndAccessControlled() throws Exception {
        JsonNode anna = login(ADMIN_EMAIL, ADMIN_PASSWORD, "android");
        String annaToken = anna.get("accessToken").asString();
        JsonNode celinaReg = registerUser("Celina");
        String celina = celinaReg.get("accessToken").asString();
        String dawid = registerUser("Dawid").get("accessToken").asString();

        byte[] photo = "zdjęcie paragonu".repeat(1000).getBytes();
        String sha = sha256(photo);
        String url = "/api/v1/blobs/" + sha;

        assertThat(call(head(url), celina, null).status()).isEqualTo(404);
        assertThat(call(put(url), celina, photo).status()).isEqualTo(201);
        assertThat(call(put(url), celina, photo).status()).isEqualTo(200);
        assertThat(call(head(url), celina, null).status()).isEqualTo(200);

        Response download = call(get(url), celina, null);
        assertThat(download.status()).isEqualTo(200);
        assertThat(download.raw().getResponse().getContentAsByteArray()).isEqualTo(photo);
        assertThat(download.raw().getResponse().getHeader("Cache-Control")).contains("immutable").contains("private");

        // Zły skrót, zły format, za duży plik
        assertThat(call(put("/api/v1/blobs/" + sha256("inny".getBytes())), celina, photo).code()).isEqualTo("hash_mismatch");
        assertThat(call(put("/api/v1/blobs/ABC"), celina, photo).code()).isEqualTo("validation_failed");
        assertThat(call(put(url).contentType(org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED)
                .content(photo), celina, null).status()).isEqualTo(415);
        byte[] big = new byte[1024 * 1024 + 1];
        assertThat(call(put("/api/v1/blobs/" + sha256(big)), celina, big).code()).isEqualTo("payload_too_large");

        // Anna nie ma dostępu, dopóki plik nie jest załącznikiem w notatniku, który widzi
        assertThat(call(get(url), annaToken, null).status()).isEqualTo(404);
        String shared = uuid();
        pushOne(celina, "notebook", shared, 0, "{\"name\":\"Wspólny\"}");
        call(post(members(shared)), celina, "{\"email\":\"admin@test.local\",\"role\":\"viewer\"}");
        String note = uuid();
        pushOne(celina, "note", note, 0, "{\"notebookId\":\"" + shared + "\"}");
        JsonNode att = pushOne(celina, "attachment", uuid(), 0, """
                {"noteId":"%s","sha256":"%s","mimeType":"image/jpeg","fileName":"paragon.jpg","size":%d}"""
                .formatted(note, sha, photo.length));
        assertThat(att.get("status").asString()).as(att.toString()).isEqualTo("applied");
        assertThat(call(get(url), annaToken, null).status()).isEqualTo(200);
        assertThat(call(get(url), dawid, null).status()).isEqualTo(404);
    }

    @Test
    void maintenancePurgesOldDataAndExpiresCursors() throws Exception {
        JsonNode reg = registerUser("Ewa");
        String ewa = reg.get("accessToken").asString();
        String inbox = reg.get("user").get("inboxNotebookId").asString();

        String note = uuid();
        pushOne(ewa, "note", note, 0, "{\"notebookId\":\"" + inbox + "\"}");
        pushOne(ewa, "block", uuid(), 0, "{\"noteId\":\"" + note + "\",\"position\":\"a0\",\"text\":\"Stare\",\"marks\":[]}");
        long cursorBefore = call(get("/api/v1/sync/changes"), ewa, null).body().get("cursor").longValue();
        pushOne(ewa, "note", note, 1, "{\"trashedAt\":\"2026-01-01T00:00:00Z\"}");
        pushOne(ewa, "note", note, 2, "{\"deleted\":true}");

        byte[] orphan = "plik bez załącznika".getBytes();
        call(put("/api/v1/blobs/" + sha256(orphan)), ewa, orphan);

        // Za 91 dni: tombstones notatki i bloku znikają, plik bez załącznika też
        Maintenance.Report report = maintenance.run(Instant.now().plus(Duration.ofDays(91)));
        assertThat(report.records()).isGreaterThanOrEqualTo(2);
        assertThat(report.blobs()).isGreaterThanOrEqualTo(1);
        assertThat(call(head("/api/v1/blobs/" + sha256(orphan)), ewa, null).status()).isEqualTo(404);

        // Klient z kursorem sprzed usuniętych tombstones musi zsynchronizować się od zera
        Response expired = call(get("/api/v1/sync/changes?cursor=" + cursorBefore), ewa, null);
        assertThat(expired.status()).isEqualTo(410);
        assertThat(expired.code()).isEqualTo("cursor_expired");
        assertThat(call(get("/api/v1/sync/changes?cursor=0"), ewa, null).status()).isEqualTo(200);
    }
}
