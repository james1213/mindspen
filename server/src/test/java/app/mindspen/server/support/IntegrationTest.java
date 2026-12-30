package app.mindspen.server.support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Wspólna baza testów przez HTTP. Każda klasa testowa wywołuje {@link #configure} ze swojej metody
 * {@code @DynamicPropertySource} — dostaje wtedy własny kontekst Springa i własną, pustą bazę.
 */
public abstract class IntegrationTest {

    public static final String ADMIN_EMAIL = "admin@test.local";
    public static final String ADMIN_PASSWORD = "haslo-administratora-1";

    public static void configure(DynamicPropertyRegistry r) {
        String url = TestDatabase.newDatabaseUrl();
        Path blobs;
        try {
            blobs = Files.createTempDirectory("mindspen-blobs");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        r.add("spring.datasource.url", () -> url);
        r.add("spring.datasource.username", () -> "postgres");
        r.add("spring.datasource.password", () -> "");
        r.add("mindspen.jwt-secret", () -> "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        r.add("mindspen.cookie-secure", () -> "false");
        r.add("mindspen.admin.email", () -> ADMIN_EMAIL);
        r.add("mindspen.admin.password", () -> ADMIN_PASSWORD);
        r.add("mindspen.blobs.dir", blobs::toString);
        r.add("mindspen.blobs.max-size", () -> "1MB");
    }

    private static final java.util.concurrent.atomic.AtomicInteger LOGINS = new java.util.concurrent.atomic.AtomicInteger();

    @Autowired
    protected WebApplicationContext context;

    protected MockMvc mvc;

    @BeforeEach
    void setUpMockMvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    public record Response(int status, JsonNode body, MvcResult raw) {
        public String code() {
            return body.path("code").asString();
        }
    }

    protected Response call(MockHttpServletRequestBuilder req, String token, Object body) throws Exception {
        if (token != null) req.header("Authorization", "Bearer " + token);
        if (body instanceof byte[] bytes) {
            req.contentType(MediaType.APPLICATION_OCTET_STREAM).content(bytes);
        } else if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON)
                    .content(body instanceof String s ? s : Fixtures.JSON.writeValueAsString(body));
        }
        MvcResult res = mvc.perform(req).andReturn();
        List<String> contractErrors = Contract.responseErrors(res);
        assertThat(contractErrors)
                .as("Odpowiedź %s %s (%d) niezgodna z api/openapi.yaml", res.getRequest().getMethod(),
                        res.getRequest().getRequestURI(), res.getResponse().getStatus())
                .isEmpty();
        String text = res.getResponse().getContentAsString();
        boolean json = res.getResponse().getContentType() != null && res.getResponse().getContentType().contains("json");
        return new Response(res.getResponse().getStatus(),
                json && !text.isEmpty() ? Fixtures.JSON.readTree(text) : Fixtures.JSON.createObjectNode(), res);
    }

    protected JsonNode login(String email, String password, String client) throws Exception {
        // Każde logowanie z innego adresu: limit prób ma własne testy, a tu nie powinien przeszkadzać
        String ip = "10.200." + LOGINS.incrementAndGet() / 250 + "." + LOGINS.get() % 250;
        Response r = call(post("/api/v1/auth/login").with(q -> { q.setRemoteAddr(ip); return q; }), null, """
                {"email":"%s","password":"%s","client":"%s","deviceName":"Test"}""".formatted(email, password, client));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    protected String adminToken() throws Exception {
        return login(ADMIN_EMAIL, ADMIN_PASSWORD, "android").get("accessToken").asString();
    }

    /** Zaprasza i rejestruje nowego użytkownika; zwraca odpowiedź rejestracji (token, user). */
    protected JsonNode registerUser(String name) throws Exception {
        String invite = call(post("/api/v1/invites"), adminToken(), "{}").body().get("token").asString();
        Response reg = call(post("/api/v1/auth/register"), null, """
                {"inviteToken":"%s","email":"%s@test.local","password":"haslo-%s-12345","displayName":"%s",
                 "client":"android","deviceName":"Telefon"}""".formatted(invite, name.toLowerCase(), name, name));
        assertThat(reg.status()).as(reg.body().toString()).isEqualTo(201);
        return reg.body();
    }

    protected static String uuid() {
        return UUID.randomUUID().toString();
    }

    /** Push jednej zmiany; zwraca wynik tej zmiany. */
    protected JsonNode pushOne(String token, String entity, String id, long baseVersion, String patchJson) throws Exception {
        Response r = call(post("/api/v1/sync/push"), token, """
                {"changes":[{"opId":"%s","entity":"%s","id":"%s","baseVersion":%d,"patch":%s}]}"""
                .formatted(uuid(), entity, id, baseVersion, patchJson));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body().get("results").get(0);
    }
}
