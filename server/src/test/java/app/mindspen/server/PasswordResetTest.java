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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Link do zmiany hasła od administratora: kto może go utworzyć, jednorazowość, ważność i koniec sesji. */
@SpringBootTest
class PasswordResetTest extends IntegrationTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        configure(r);
    }

    @Autowired
    JdbcClient jdbc;

    private Response createLink(String token, String userId) throws Exception {
        return call(post("/api/v1/users/" + userId + "/password-reset"), token, null);
    }

    /** Token z linku; każde żądanie z innego adresu, żeby limit prób nie mieszał się do testu. */
    private String link(String userId) throws Exception {
        Response r = createLink(adminToken(), userId);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        String url = r.body().get("url").asString();
        assertThat(url).contains("/reset#");
        return url.substring(url.indexOf('#') + 1);
    }

    private int client = 1;

    private Response check(String token) throws Exception {
        String ip = "10.0.0." + client++;
        return call(post("/api/v1/auth/password-reset/check").with(q -> { q.setRemoteAddr(ip); return q; }), null,
                "{\"token\":\"%s\"}".formatted(token));
    }

    private Response reset(String token, String password) throws Exception {
        String ip = "10.0.1." + client++;
        return call(post("/api/v1/auth/password-reset").with(q -> { q.setRemoteAddr(ip); return q; }), null,
                "{\"token\":\"%s\",\"newPassword\":\"%s\"}".formatted(token, password));
    }

    private int loginStatus(String email, String password) throws Exception {
        return call(post("/api/v1/auth/login"), null, """
                {"email":"%s","password":"%s","client":"android","deviceName":"X"}""".formatted(email, password)).status();
    }

    @Test
    void linkSetsNewPasswordOnceAndEndsSessions() throws Exception {
        JsonNode reg = registerUser("Babcia");
        String phone = reg.get("accessToken").asString();
        String id = reg.get("user").get("id").asString();
        String token = link(id);

        // Samo utworzenie linku niczego nie zmienia
        assertThat(call(get("/api/v1/me"), phone, null).status()).isEqualTo(200);
        assertThat(loginStatus("babcia@test.local", "haslo-Babcia-12345")).isEqualTo(200);
        // W bazie nie ma tokenu, tylko jego skrót
        assertThat(jdbc.sql("select count(*) from password_resets where encode(token_hash, 'escape') like ?").param("%" + token + "%")
                .query(Long.class).single()).isZero();

        JsonNode check = check(token).body();
        assertThat(check.get("valid").booleanValue()).isTrue();
        assertThat(check.get("email").asString()).isEqualTo("babcia@test.local");

        // Za krótkie hasło nie zużywa linku
        assertThat(reset(token, "krotkie").code()).isEqualTo("validation_failed");
        assertThat(reset(token, "zupelnie-nowe-haslo").status()).isEqualTo(204);

        assertThat(loginStatus("babcia@test.local", "haslo-Babcia-12345")).isEqualTo(401);
        assertThat(loginStatus("babcia@test.local", "zupelnie-nowe-haslo")).isEqualTo(200);
        assertThat(call(get("/api/v1/me"), phone, null).code()).isEqualTo("session_revoked");

        // Drugi raz ten sam link nie działa
        assertThat(check(token).body().get("valid").booleanValue()).isFalse();
        assertThat(reset(token, "jeszcze-inne-haslo").code()).isEqualTo("reset_invalid");
        assertThat(loginStatus("babcia@test.local", "zupelnie-nowe-haslo")).isEqualTo(200);
    }

    @Test
    void newerLinkOrPasswordChangeOrTimeInvalidateTheLink() throws Exception {
        JsonNode reg = registerUser("Wujek");
        String id = reg.get("user").get("id").asString();

        String first = link(id);
        String second = link(id);
        assertThat(reset(first, "haslo-z-pierwszego").code()).isEqualTo("reset_invalid");
        assertThat(check(second).body().get("valid").booleanValue()).isTrue();

        assertThat(call(post("/api/v1/me/password"), reg.get("accessToken").asString(),
                "{\"currentPassword\":\"haslo-Wujek-12345\",\"newPassword\":\"sam-sobie-zmienilem\"}").status()).isEqualTo(204);
        assertThat(reset(second, "haslo-z-drugiego").code()).isEqualTo("reset_invalid");

        String third = link(id);
        jdbc.sql("update password_resets set expires_at = now() - interval '1 second'").update();
        assertThat(check(third).body().get("valid").booleanValue()).isFalse();
        assertThat(reset(third, "haslo-z-trzeciego").code()).isEqualTo("reset_invalid");
        assertThat(loginStatus("wujek@test.local", "sam-sobie-zmienilem")).isEqualTo(200);
    }

    @Test
    void onlyAdminSeesUsersAndCreatesLinks() throws Exception {
        JsonNode reg = registerUser("Ciocia");
        String ciocia = reg.get("accessToken").asString();
        String id = reg.get("user").get("id").asString();
        assertThat(call(get("/api/v1/users"), ciocia, null).code()).isEqualTo("forbidden");
        assertThat(createLink(ciocia, id).code()).isEqualTo("forbidden");
        assertThat(call(get("/api/v1/users"), null, null).status()).isEqualTo(401);
        assertThat(createLink(null, id).status()).isEqualTo(401);
        assertThat(createLink(adminToken(), uuid()).status()).isEqualTo(404);

        Response list = call(get("/api/v1/users"), adminToken(), null);
        List<String> emails = new ArrayList<>();
        list.body().forEach(u -> emails.add(u.get("email").asString()));
        assertThat(emails).contains(ADMIN_EMAIL, "ciocia@test.local").isSorted();
        assertThat(list.body().toString()).doesNotContain("password").doesNotContain("argon2");
    }

    @Test
    void serverWithoutMailSaysSo() throws Exception {
        assertThat(call(get("/api/v1/health"), null, null).body().get("mail").booleanValue()).isFalse();
        assertThat(call(post("/api/v1/auth/password-reset/request"), null, "{\"email\":\"admin@test.local\"}").code()).isEqualTo("mail_disabled");
        assertThat(call(post("/api/v1/invites"), adminToken(), "{\"email\":\"x@test.local\",\"sendMail\":true}").code()).isEqualTo("mail_disabled");
        String token = call(post("/api/v1/invites"), adminToken(), "{}").body().get("token").asString();
        assertThat(call(get("/api/v1/invites/check/" + token), null, null).body().get("confirmEmail").booleanValue()).isFalse();
    }

    @Test
    void guessingTokensIsLimited() throws Exception {
        Response last = null;
        for (int i = 0; i < 11; i++) {
            last = call(post("/api/v1/auth/password-reset").with(q -> { q.setRemoteAddr("10.9.9.9"); return q; }), null,
                    "{\"token\":\"zgadywany-token-%d-xxxxxxxx\",\"newPassword\":\"nowe-haslo-1234\"}".formatted(i));
        }
        assertThat(last.status()).isEqualTo(429);
    }
}
