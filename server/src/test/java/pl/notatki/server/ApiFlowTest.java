package pl.notatki.server;

import java.util.UUID;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import pl.notatki.server.support.Fixtures;
import pl.notatki.server.support.TestDatabase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Pełna ścieżka przez HTTP: logowanie, zaproszenie, rejestracja, synchronizacja, sesje. */
@SpringBootTest
class ApiFlowTest {

    static final String ADMIN_EMAIL = "admin@test.local";
    static final String ADMIN_PASSWORD = "haslo-administratora-1";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", TestDatabase::newDatabaseUrl);
        r.add("spring.datasource.username", () -> "postgres");
        r.add("spring.datasource.password", () -> "");
        r.add("notatki.jwt-secret", () -> "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        r.add("notatki.cookie-secure", () -> "false");
        r.add("notatki.admin.email", () -> ADMIN_EMAIL);
        r.add("notatki.admin.password", () -> ADMIN_PASSWORD);
    }

    @Autowired
    WebApplicationContext context;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    // ------------------------------------------------------------------ pomocnicze

    record Response(int status, JsonNode body, MvcResult raw) {
        String code() {
            return body.path("code").asString();
        }
    }

    Response call(MockHttpServletRequestBuilder req, String token, Object body) throws Exception {
        if (token != null) req.header("Authorization", "Bearer " + token);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON)
                    .content(body instanceof String s ? s : Fixtures.JSON.writeValueAsString(body));
        }
        MvcResult res = mvc.perform(req).andReturn();
        String text = res.getResponse().getContentAsString();
        return new Response(res.getResponse().getStatus(), text.isEmpty() ? Fixtures.JSON.createObjectNode()
                : Fixtures.JSON.readTree(text), res);
    }

    JsonNode login(String email, String password, String client) throws Exception {
        Response r = call(post("/api/v1/auth/login"), null, """
                {"email":"%s","password":"%s","client":"%s","deviceName":"Test"}""".formatted(email, password, client));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    static String uuid() {
        return UUID.randomUUID().toString();
    }

    // ------------------------------------------------------------------ testy

    @Test
    void healthIsPublic() throws Exception {
        Response r = call(get("/api/v1/health"), null, null);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().get("status").asString()).isEqualTo("ok");
    }

    @Test
    void errorsUseProblemDetailsWithCode() throws Exception {
        Response noToken = call(get("/api/v1/me"), null, null);
        assertThat(noToken.status()).isEqualTo(401);
        assertThat(noToken.code()).isEqualTo("unauthorized");
        assertThat(noToken.raw().getResponse().getContentType()).startsWith("application/problem+json");

        Response badPassword = call(post("/api/v1/auth/login"), null, """
                {"email":"%s","password":"zle-haslo-123","client":"android","deviceName":"X"}""".formatted(ADMIN_EMAIL));
        assertThat(badPassword.status()).isEqualTo(401);
        assertThat(badPassword.code()).isEqualTo("invalid_credentials");

        Response invalid = call(post("/api/v1/auth/login"), null, """
                {"email":"to-nie-email","password":"x","client":"telewizor","deviceName":"X"}""");
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.code()).isEqualTo("validation_failed");
        assertThat(invalid.body().get("errors").size()).isEqualTo(2);

        Response garbage = call(get("/api/v1/me"), "nie.jest.tokenem", null);
        assertThat(garbage.status()).isEqualTo(401);
    }

    @Test
    void fullFamilyFlow() throws Exception {
        // Administrator loguje się na telefonie
        JsonNode admin = login(ADMIN_EMAIL, ADMIN_PASSWORD, "android");
        String adminToken = admin.get("accessToken").asString();
        assertThat(admin.get("refreshToken").isString()).isTrue();
        assertThat(admin.get("user").get("role").asString()).isEqualTo("admin");
        String adminInbox = admin.get("user").get("inboxNotebookId").asString();

        // Zaproszenie dla Bartka
        Response invite = call(post("/api/v1/invites"), adminToken, "{\"email\":\"Bartek@Test.local\"}");
        assertThat(invite.status()).as(invite.body().toString()).isEqualTo(201);
        String inviteToken = invite.body().get("token").asString();
        assertThat(invite.body().get("url").asString()).contains(inviteToken);
        assertThat(call(get("/api/v1/invites/check/" + inviteToken), null, null).body().get("valid").booleanValue()).isTrue();

        // Rejestracja w przeglądarce: refresh token tylko w ciasteczku
        Response reg = call(post("/api/v1/auth/register"), null, """
                {"inviteToken":"%s","email":"bartek@test.local","password":"haslo-bartka-123","displayName":"Bartek",
                 "client":"web","deviceName":"Firefox"}""".formatted(inviteToken));
        assertThat(reg.status()).as(reg.body().toString()).isEqualTo(201);
        assertThat(reg.body().get("refreshToken").isNull()).isTrue();
        Cookie cookie = reg.raw().getResponse().getCookie("refresh_token");
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isTrue();
        String bartek = reg.body().get("accessToken").asString();
        String bartekInbox = reg.body().get("user").get("inboxNotebookId").asString();

        // Zaproszenie jest jednorazowe
        Response again = call(post("/api/v1/auth/register"), null, """
                {"inviteToken":"%s","email":"inny@test.local","password":"haslo-innego-123","displayName":"Inny",
                 "client":"android","deviceName":"X"}""".formatted(inviteToken));
        assertThat(again.code()).isEqualTo("invite_invalid");

        // Bartek zapisuje notatkę offline i wysyła ją
        String note = uuid();
        String block = uuid();
        Response push = call(post("/api/v1/sync/push"), bartek, """
                {"changes":[
                  {"opId":"%s","entity":"note","id":"%s","baseVersion":0,"patch":{"notebookId":"%s"}},
                  {"opId":"%s","entity":"block","id":"%s","baseVersion":0,
                   "patch":{"noteId":"%s","position":"a0","text":"Kupić prezent","marks":[{"type":"bold","start":0,"end":5}]}}
                ]}""".formatted(uuid(), note, bartekInbox, uuid(), block, note));
        assertThat(push.status()).as(push.body().toString()).isEqualTo(200);
        assertThat(push.body().get("results").get(0).get("status").asString()).isEqualTo("applied");
        assertThat(push.body().get("results").get(1).get("record").get("text").asString()).isEqualTo("Kupić prezent");

        // Administrator nie może pisać w Skrzynce Bartka i nie dostaje rekordu
        Response foreign = call(post("/api/v1/sync/push"), adminToken, """
                {"changes":[{"opId":"%s","entity":"block","id":"%s","baseVersion":1,"patch":{"checked":true}}]}"""
                .formatted(uuid(), block));
        assertThat(foreign.body().get("results").get(0).get("reason").asString()).isEqualTo("forbidden");
        assertThat(foreign.body().get("results").get(0).get("record").isNull()).isTrue();

        // Pull: Bartek widzi swoją Skrzynkę, członkostwo, notatkę i blok — i nic z danych administratora
        Response pull = call(get("/api/v1/sync/changes?cursor=0"), bartek, null);
        assertThat(pull.status()).isEqualTo(200);
        JsonNode records = pull.body().get("records");
        assertThat(records.size()).isEqualTo(4);
        records.forEach(r -> assertThat(r.toString()).doesNotContain(adminInbox));
        assertThat(pull.body().get("hasMore").booleanValue()).isFalse();
        long cursor = pull.body().get("cursor").longValue();
        assertThat(call(get("/api/v1/sync/changes?cursor=" + cursor), bartek, null).body().get("records").size()).isZero();

        // Stronicowanie
        Response page = call(get("/api/v1/sync/changes?cursor=0&limit=3"), bartek, null);
        assertThat(page.body().get("records").size()).isEqualTo(3);
        assertThat(page.body().get("hasMore").booleanValue()).isTrue();

        // Backfill notatnika, do którego nie należy — 403
        assertThat(call(get("/api/v1/sync/changes?notebookId=" + adminInbox), bartek, null).status()).isEqualTo(403);

        // Niepoprawna koperta push → 400; niepoprawne pole łatki → rejected/validation_failed
        assertThat(call(post("/api/v1/sync/push"), bartek, "{\"changes\":[]}").code()).isEqualTo("validation_failed");
        Response badField = call(post("/api/v1/sync/push"), bartek, """
                {"changes":[{"opId":"%s","entity":"block","id":"%s","baseVersion":1,"patch":{"indent":99}}]}"""
                .formatted(uuid(), block));
        assertThat(badField.body().get("results").get(0).get("reason").asString()).isEqualTo("validation_failed");

        // Zmiana nazwy trafia też do rekordu członkostwa (z nowym seq)
        Response renamed = call(patch("/api/v1/me"), bartek, "{\"displayName\":\"Bartosz\"}");
        assertThat(renamed.body().get("displayName").asString()).isEqualTo("Bartosz");
        JsonNode afterRename = call(get("/api/v1/sync/changes?cursor=" + cursor), bartek, null).body().get("records");
        assertThat(afterRename.get(0).get("displayName").asString()).isEqualTo("Bartosz");

        // Odświeżenie przez ciasteczko — stare ciasteczko jest potem bezużyteczne,
        // a jego ponowne użycie kończy całą sesję (ochrona przed kradzieżą tokenu)
        Response refreshed = call(post("/api/v1/auth/refresh").cookie(cookie), null, null);
        assertThat(refreshed.status()).as(refreshed.body().toString()).isEqualTo(200);
        String bartek2 = refreshed.body().get("accessToken").asString();
        assertThat(call(get("/api/v1/me"), bartek2, null).status()).isEqualTo(200);
        Response reuse = call(post("/api/v1/auth/refresh").cookie(cookie), null, null);
        assertThat(reuse.code()).isEqualTo("session_revoked");
        Response afterTheft = call(get("/api/v1/me"), bartek2, null);
        assertThat(afterTheft.status()).isEqualTo(401);
        assertThat(afterTheft.code()).isEqualTo("session_revoked");
    }

    @Test
    void sessionsCanBeListedRevokedAndLoggedOut() throws Exception {
        JsonNode phone = login(ADMIN_EMAIL, ADMIN_PASSWORD, "android");
        JsonNode laptop = login(ADMIN_EMAIL, ADMIN_PASSWORD, "desktop");
        String phoneToken = phone.get("accessToken").asString();
        String laptopToken = laptop.get("accessToken").asString();

        // Odświeżenie tokenem z treści żądania (Android/Windows)
        Response refreshed = call(post("/api/v1/auth/refresh"), null,
                "{\"refreshToken\":\"" + phone.get("refreshToken").asString() + "\"}");
        assertThat(refreshed.status()).isEqualTo(200);
        assertThat(refreshed.body().get("refreshToken").asString()).isNotEqualTo(phone.get("refreshToken").asString());

        Response list = call(get("/api/v1/auth/sessions"), phoneToken, null);
        assertThat(list.body().size()).isGreaterThanOrEqualTo(2);

        // Zdalne wylogowanie laptopa z telefonu działa od razu
        String laptopSession = laptop.get("sessionId").asString();
        assertThat(call(delete("/api/v1/auth/sessions/" + laptopSession), phoneToken, null).status()).isEqualTo(204);
        assertThat(call(get("/api/v1/me"), laptopToken, null).code()).isEqualTo("session_revoked");

        // Wylogowanie bieżącej sesji
        assertThat(call(post("/api/v1/auth/logout"), phoneToken, null).status()).isEqualTo(204);
        assertThat(call(get("/api/v1/me"), phoneToken, null).code()).isEqualTo("session_revoked");
    }

    @Test
    void onlyAdminManagesInvites() throws Exception {
        String adminToken = login(ADMIN_EMAIL, ADMIN_PASSWORD, "android").get("accessToken").asString();
        String token = call(post("/api/v1/invites"), adminToken, "{}").body().get("token").asString();
        Response reg = call(post("/api/v1/auth/register"), null, """
                {"inviteToken":"%s","email":"celina@test.local","password":"haslo-celiny-123","displayName":"Celina",
                 "client":"android","deviceName":"X"}""".formatted(token));
        String celina = reg.body().get("accessToken").asString();
        assertThat(call(get("/api/v1/invites"), celina, null).status()).isEqualTo(403);
        assertThat(call(post("/api/v1/invites"), celina, "{}").code()).isEqualTo("forbidden");

        // Ten sam e-mail drugi raz → 409
        String token2 = call(post("/api/v1/invites"), adminToken, "{}").body().get("token").asString();
        Response dup = call(post("/api/v1/auth/register"), null, """
                {"inviteToken":"%s","email":"CELINA@test.local","password":"haslo-celiny-123","displayName":"C",
                 "client":"android","deviceName":"X"}""".formatted(token2));
        assertThat(dup.status()).isEqualTo(409);
        assertThat(dup.code()).isEqualTo("email_taken");

        // Zmiana hasła wymaga obecnego hasła
        Response wrong = call(post("/api/v1/me/password"), celina,
                "{\"currentPassword\":\"zle-haslo-000\",\"newPassword\":\"nowe-haslo-1234\"}");
        assertThat(wrong.status()).isEqualTo(400);
        Response ok = call(post("/api/v1/me/password"), celina,
                "{\"currentPassword\":\"haslo-celiny-123\",\"newPassword\":\"nowe-haslo-1234\"}");
        assertThat(ok.status()).isEqualTo(204);
        login("celina@test.local", "nowe-haslo-1234", "web");
    }
}
