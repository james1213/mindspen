package app.mindspen.server;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import app.mindspen.server.support.FakeSmtp;
import app.mindspen.server.support.IntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Poczta: zaproszenia, kod potwierdzający adres przy zakładaniu konta i link do nowego hasła. */
@SpringBootTest
class MailTest extends IntegrationTest {

    private static final FakeSmtp SMTP = new FakeSmtp();
    private static final long WAIT = 5_000;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        configure(r);
        r.add("mindspen.public-url", () -> "https://notatki.example/");
        r.add("mindspen.mail.host", () -> "localhost");
        r.add("mindspen.mail.port", SMTP::port);
        r.add("mindspen.mail.security", () -> "none");
        r.add("mindspen.mail.from", () -> "no-reply@notatki.example");
    }

    @Autowired
    JdbcClient jdbc;

    private int client = 1;

    @BeforeEach
    void emptyMailbox() {
        SMTP.reject = false;
        SMTP.clear();
    }

    /** Każde żądanie z innego adresu, żeby limit prób nie mieszał się do testu. */
    private MockHttpServletRequestBuilder from(MockHttpServletRequestBuilder req) {
        String ip = "10.1.0." + client++;
        return req.with(q -> { q.setRemoteAddr(ip); return q; });
    }

    private static String find(String regex, String text) {
        Matcher m = Pattern.compile(regex).matcher(text);
        assertThat(m.find()).as(regex + " w: " + text).isTrue();
        return m.group(1);
    }

    private JsonNode invite(String body) throws Exception {
        Response r = call(post("/api/v1/invites"), adminToken(), body);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r.body();
    }

    private boolean needsCode(String token) throws Exception {
        JsonNode c = call(from(get("/api/v1/invites/check/" + token)), null, null).body();
        assertThat(c.get("valid").booleanValue()).isTrue();
        return c.get("confirmEmail").booleanValue();
    }

    private Response register(String token, String email, String code) throws Exception {
        return call(from(post("/api/v1/auth/register")), null, """
                {"inviteToken":"%s","email":"%s","password":"haslo-testowe-123","displayName":"Osoba","client":"android",
                 "deviceName":"Telefon","emailCode":%s}""".formatted(token, email, code == null ? "null" : "\"" + code + "\""));
    }

    private Response sendCode(String token, String email) throws Exception {
        return call(from(post("/api/v1/auth/register/code")), null, "{\"inviteToken\":\"%s\",\"email\":\"%s\"}".formatted(token, email));
    }

    private Response forgot(String email) throws Exception {
        return call(from(post("/api/v1/auth/password-reset/request")), null, "{\"email\":\"%s\"}".formatted(email));
    }

    private Response reset(String token, String password) throws Exception {
        return call(from(post("/api/v1/auth/password-reset")), null, "{\"token\":\"%s\",\"newPassword\":\"%s\"}".formatted(token, password));
    }

    @Test
    void mailedInviteConfirmsTheAddressByItself() throws Exception {
        assertThat(call(get("/api/v1/health"), null, null).body().get("mail").booleanValue()).isTrue();
        call(patch("/api/v1/me"), adminToken(), "{\"displayName\":\"Żaneta <b>\"}");

        JsonNode created = invite("{\"email\":\"Babcia@Test.local\",\"expiresInDays\":14,\"sendMail\":true}");
        assertThat(created.get("invite").get("mailedAt").asString()).isNotEmpty();
        FakeSmtp.Mail mail = SMTP.next(WAIT);
        assertThat(mail.to()).isEqualTo("babcia@test.local");
        assertThat(mail.from()).contains("no-reply@notatki.example").contains("Mind's Pen");
        assertThat(mail.subject()).isEqualTo("Zaproszenie do Mind's Pen");
        assertThat(mail.text()).contains("Żaneta <b> zaprasza Cię");
        assertThat(mail.html()).contains("Żaneta &lt;b&gt; zaprasza").doesNotContain("<b>");
        assertThat(mail.raw().getHeader("Auto-Submitted")).containsExactly("auto-generated");
        assertThat(mail.raw().getMessageID()).endsWith("@notatki.example>");
        String token = find("https://notatki\\.example/register\\?invite=(\\S+)", mail.text());

        // Link dla administratora jest inny i nie dowodzi, że ktoś czyta tę pocztę
        String copied = created.get("token").asString();
        assertThat(copied).isNotEqualTo(token);
        assertThat(needsCode(copied)).isTrue();
        assertThat(register(copied, "babcia@test.local", null).code()).isEqualTo("email_code_required");

        assertThat(needsCode(token)).isFalse();
        assertThat(register(token, "ktos-inny@test.local", null).code()).isEqualTo("invite_invalid");
        assertThat(register(token, "babcia@test.local", null).status()).isEqualTo(201);
        // Jedno zaproszenie — jedno konto, niezależnie od linku
        assertThat(sendCode(copied, "babcia@test.local").code()).isEqualTo("invite_invalid");
    }

    @Test
    void copiedInviteNeedsCodeSentToTheAddress() throws Exception {
        String token = invite("{}").get("token").asString();
        assertThat(needsCode(token)).isTrue();
        assertThat(register(token, "wujek@test.local", null).code()).isEqualTo("email_code_required");
        assertThat(register(token, "wujek@test.local", "123456").code()).isEqualTo("email_code_invalid");

        assertThat(sendCode(token, "Wujek@test.local").status()).isEqualTo(204);
        FakeSmtp.Mail mail = SMTP.next(WAIT);
        assertThat(mail.to()).isEqualTo("wujek@test.local");
        String code = find("\\b(\\d{6})\\b", mail.text());
        assertThat(mail.subject()).contains(code);
        assertThat(mail.html()).contains(code);

        // Kod potwierdza tylko ten adres, na który przyszedł
        assertThat(register(token, "inny@test.local", code).code()).isEqualTo("email_code_invalid");
        // Za krótkie hasło czy zły format kodu nie zużywają prób
        assertThat(register(token, "wujek@test.local", "12 456").code()).isEqualTo("validation_failed");
        String wrong = code.equals("000000") ? "000001" : "000000";
        for (int i = 0; i < 4; i++) assertThat(register(token, "wujek@test.local", wrong).code()).isEqualTo("email_code_invalid");
        assertThat(register(token, "wujek@test.local", code).status()).isEqualTo(201);
    }

    @Test
    void codeExpiresAfterFiveAttemptsOrFifteenMinutesAndCanBeSentAgain() throws Exception {
        String token = invite("{\"email\":\"ciocia@test.local\"}").get("token").asString();
        assertThat(sendCode(token, "inna@test.local").code()).isEqualTo("invite_invalid");
        sendCode(token, "ciocia@test.local");
        String first = find("\\b(\\d{6})\\b", SMTP.next(WAIT).text());
        String wrong = first.equals("000000") ? "000001" : "000000";
        for (int i = 0; i < 5; i++) register(token, "ciocia@test.local", wrong);
        assertThat(register(token, "ciocia@test.local", first).code()).isEqualTo("email_code_invalid");

        sendCode(token, "ciocia@test.local");
        String second = find("\\b(\\d{6})\\b", SMTP.next(WAIT).text());
        jdbc.sql("update email_codes set expires_at = now() - interval '1 second'").update();
        assertThat(register(token, "ciocia@test.local", second).code()).isEqualTo("email_code_invalid");

        sendCode(token, "ciocia@test.local");
        String third = find("\\b(\\d{6})\\b", SMTP.next(WAIT).text());
        assertThat(register(token, "ciocia@test.local", third).status()).isEqualTo(201);
        // Kodu nie ma w bazie, jest skrót
        assertThat(jdbc.sql("select encode(code_hash, 'escape') from email_codes").query(String.class).list()).noneMatch(h -> h.contains(third));

        // Zajęty adres: od razu informacja, bez wysyłania kodu
        SMTP.clear();
        String next = invite("{}").get("token").asString();
        assertThat(sendCode(next, "ciocia@test.local").code()).isEqualTo("email_taken");
        assertThat(SMTP.next(300)).isNull();
    }

    @Test
    void forgottenPasswordIsResetFromTheMail() throws Exception {
        String token = invite("{\"email\":\"kuzyn@test.local\",\"sendMail\":true}").get("invite").get("id").asString();
        assertThat(token).isNotEmpty();
        JsonNode reg = register(find("invite=(\\S+)", SMTP.next(WAIT).text()), "kuzyn@test.local", null).body();
        String phone = reg.get("accessToken").asString();

        // Nie ma takiego konta: ta sama odpowiedź, żadnej wiadomości
        assertThat(forgot("nie-ma@test.local").status()).isEqualTo(204);
        assertThat(SMTP.next(500)).isNull();

        assertThat(forgot("Kuzyn@Test.local").status()).isEqualTo(204);
        FakeSmtp.Mail mail = SMTP.next(WAIT);
        assertThat(mail.to()).isEqualTo("kuzyn@test.local");
        String first = find("https://notatki\\.example/reset#(\\S+)", mail.text());
        forgot("kuzyn@test.local");
        String second = find("/reset#(\\S+)", SMTP.next(WAIT).text());

        // Druga prośba nie unieważnia pierwszego linku; sama prośba niczego nie zmienia
        assertThat(call(get("/api/v1/me"), phone, null).status()).isEqualTo(200);
        assertThat(jdbc.sql("select bool_and(expires_at between now() + interval '55 minutes' and now() + interval '61 minutes') from password_resets")
                .query(Boolean.class).single()).isTrue();
        assertThat(reset(first, "zupelnie-nowe-haslo").status()).isEqualTo(204);
        assertThat(call(get("/api/v1/me"), phone, null).code()).isEqualTo("session_revoked");
        assertThat(login("kuzyn@test.local", "zupelnie-nowe-haslo", "android").get("accessToken").asString()).isNotEmpty();
        assertThat(reset(second, "jeszcze-inne-haslo").code()).isEqualTo("reset_invalid");
    }

    @Test
    void mailServerFailureLeavesTheLinkToPassOn() throws Exception {
        SMTP.reject = true;
        JsonNode created = invite("{\"email\":\"sasiad@test.local\",\"sendMail\":true}");
        assertThat(created.get("invite").get("mailedAt").isNull()).isTrue();
        String token = created.get("token").asString();
        Response failed = sendCode(token, "sasiad@test.local");
        assertThat(failed.status()).isEqualTo(503);
        assertThat(failed.code()).isEqualTo("mail_failed");

        SMTP.reject = false;
        assertThat(sendCode(token, "sasiad@test.local").status()).isEqualTo(204);
        assertThat(register(token, "sasiad@test.local", find("\\b(\\d{6})\\b", SMTP.next(WAIT).text())).status()).isEqualTo(201);
    }

    @Test
    void mailsAreLimitedAndOnlyAdminInvites() throws Exception {
        for (int i = 0; i < 5; i++) assertThat(forgot("zalewany@test.local").status()).isEqualTo(204);
        assertThat(forgot("ZALEWANY@test.local").status()).isEqualTo(429);
        String token = invite("{}").get("token").asString();
        for (int i = 0; i < 5; i++) assertThat(sendCode(token, "adres" + i + "@test.local").status()).isEqualTo(204);
        assertThat(sendCode(token, "adres6@test.local").status()).isEqualTo(429);

        assertThat(call(post("/api/v1/invites"), adminToken(), "{\"sendMail\":true}").code()).isEqualTo("validation_failed");
        assertThat(call(post("/api/v1/invites"), null, "{\"email\":\"x@test.local\",\"sendMail\":true}").status()).isEqualTo(401);
    }
}
