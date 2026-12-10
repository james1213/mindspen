package app.mindspen.server;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import app.mindspen.server.support.Fixtures;
import app.mindspen.server.support.IntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;

/** Powiadomienia na żywo przez /api/v1/sync/ws (prawdziwy serwer HTTP na losowym porcie). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebSocketTest extends IntegrationTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        configure(r);
    }

    @LocalServerPort
    int port;

    /** Klient WebSocket z JDK, zbierający wiadomości i kod zamknięcia. */
    static final class Client implements WebSocket.Listener {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder partial = new StringBuilder();
        WebSocket socket;

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                messages.add(partial.toString());
                partial.setLength(0);
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        JsonNode next() throws InterruptedException {
            String m = messages.poll(5, TimeUnit.SECONDS);
            assertThat(m).as("oczekiwano wiadomości z serwera").isNotNull();
            return Fixtures.JSON.readTree(m);
        }

        void send(String text) {
            socket.sendText(text, true).join();
        }
    }

    Client connect() {
        Client c = new Client();
        c.socket = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/api/v1/sync/ws"), c)
                .join();
        return c;
    }

    @Test
    void notifiesOnlyAboutVisibleChanges() throws Exception {
        String anna = adminToken();
        JsonNode bartekReg = registerUser("Bartek");
        String bartek = bartekReg.get("accessToken").asString();
        String bartekInbox = bartekReg.get("user").get("inboxNotebookId").asString();
        String annaInbox = login(ADMIN_EMAIL, ADMIN_PASSWORD, "web").get("user").get("inboxNotebookId").asString();

        Client ws = connect();
        ws.send("{\"type\":\"auth\",\"accessToken\":\"" + bartek + "\"}");
        assertThat(ws.next().get("type").asString()).isEqualTo("ready");

        ws.send("{\"type\":\"ping\"}");
        assertThat(ws.next().get("type").asString()).isEqualTo("pong");

        // Zmiana Anny w jej Skrzynce nie dotyczy Bartka
        pushOne(anna, "note", uuid(), 0, "{\"notebookId\":\"" + annaInbox + "\"}");
        assertThat(ws.messages.poll(1, TimeUnit.SECONDS)).isNull();

        // Zmiana w Skrzynce Bartka (np. z jego telefonu) → powiadomienie z aktualnym kursorem
        JsonNode result = pushOne(bartek, "note", uuid(), 0, "{\"notebookId\":\"" + bartekInbox + "\"}");
        JsonNode changed = ws.next();
        assertThat(changed.get("type").asString()).isEqualTo("changed");
        assertThat(changed.get("cursor").longValue()).isEqualTo(result.get("record").get("seq").longValue());
        ws.socket.sendClose(WebSocket.NORMAL_CLOSURE, "").join();
    }

    @Test
    void rejectsInvalidTokenAndRevokedSession() throws Exception {
        Client bad = connect();
        bad.send("{\"type\":\"auth\",\"accessToken\":\"zly-token\"}");
        assertThat(bad.closed.get(5, TimeUnit.SECONDS)).isEqualTo(4401);

        JsonNode session = login(ADMIN_EMAIL, ADMIN_PASSWORD, "desktop");
        String token = session.get("accessToken").asString();
        Client ws = connect();
        ws.send("{\"type\":\"auth\",\"accessToken\":\"" + token + "\"}");
        assertThat(ws.next().get("type").asString()).isEqualTo("ready");

        // Wylogowanie zamyka kanał przy najbliższym powiadomieniu
        call(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/logout"), token, null);
        String other = adminToken();
        pushOne(other, "notebook", uuid(), 0, "{\"name\":\"Wyzwalacz\"}");
        assertThat(ws.closed.get(5, TimeUnit.SECONDS)).isEqualTo(4401);
    }
}
