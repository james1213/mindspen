package app.mindspen.server;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import app.mindspen.server.support.FakeSmtp;
import app.mindspen.server.support.IntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Konto założone od ręki przez administratora: nazwa, e-mail i hasło, bez zaproszenia i bez poczty. */
@SpringBootTest
class CreateUserTest extends IntegrationTest {

    private static final FakeSmtp SMTP = new FakeSmtp();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        configure(r);
        r.add("mindspen.mail.host", () -> "localhost");
        r.add("mindspen.mail.port", SMTP::port);
        r.add("mindspen.mail.security", () -> "none");
        r.add("mindspen.mail.from", () -> "no-reply@notatki.example");
    }

    private Response create(String token, String name, String email, String password) throws Exception {
        return call(post("/api/v1/users"), token, Map.of("displayName", name, "email", email, "password", password));
    }

    @Test
    void accountWorksAtOnceAndNothingIsMailed() throws Exception {
        Response created = create(adminToken(), " Babcia Żosia ", "Zosia@Test.local", "haslo-babci-123");
        assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
        assertThat(created.body().get("email").asString()).isEqualTo("zosia@test.local");
        assertThat(created.body().get("displayName").asString()).isEqualTo("Babcia Żosia");
        assertThat(created.body().get("role").asString()).isEqualTo("member");
        assertThat(created.body().toString()).doesNotContain("haslo");

        String token = login("zosia@test.local", "haslo-babci-123", "android").get("accessToken").asString();
        assertThat(call(get("/api/v1/sync/changes?cursor=0"), token, null).body().get("records").toString()).contains("\"kind\":\"inbox\"");
        assertThat(SMTP.next(300)).isNull(); // mimo włączonej poczty

        // Zapomniane hasło działa jak na każdym innym koncie
        assertThat(call(post("/api/v1/auth/password-reset/request"), null, "{\"email\":\"zosia@test.local\"}").status()).isEqualTo(204);
        assertThat(SMTP.next(5_000).to()).isEqualTo("zosia@test.local");
    }

    @Test
    void onlyAdminCreatesAndDataIsChecked() throws Exception {
        String admin = adminToken();
        assertThat(create(admin, "Ola", "ola@test.local", "haslo-oli-12345").status()).isEqualTo(201);
        Response taken = create(admin, "Inna Ola", "OLA@test.local", "inne-haslo-123");
        assertThat(taken.status()).isEqualTo(409);
        assertThat(taken.code()).isEqualTo("email_taken");
        assertThat(create(admin, " ", "a@test.local", "haslo-dobre-1").code()).isEqualTo("validation_failed");
        assertThat(create(admin, "Adam", "adam", "haslo-dobre-1").code()).isEqualTo("validation_failed");
        assertThat(create(admin, "Adam", "adam@test.local", "123456789").code()).isEqualTo("validation_failed");

        String ola = login("ola@test.local", "haslo-oli-12345", "android").get("accessToken").asString();
        assertThat(create(ola, "Nowy", "nowy@test.local", "haslo-nowego-1").code()).isEqualTo("forbidden");
        assertThat(create(null, "Nowy", "nowy@test.local", "haslo-nowego-1").status()).isEqualTo(401);
    }
}
