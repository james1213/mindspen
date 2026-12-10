package app.mindspen.server.sync.ws;

import java.io.IOException;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import app.mindspen.server.auth.SessionRepository;

/**
 * Kanał powiadomień `/api/v1/sync/ws` (api/README.md, rozdział 6.4). Pierwsza wiadomość musi być
 * {"type":"auth","accessToken":"…"} w ciągu 5 s — token nie trafia do adresu URL ani logów.
 */
@Component
public class SyncWebSocketHandler extends TextWebSocketHandler {

    static final CloseStatus UNAUTHORIZED = new CloseStatus(4401, "unauthorized");
    private static final String SOCKET = "socket";
    private static final String AUTHED = "authed";

    private final JwtDecoder jwtDecoder;
    private final SessionRepository sessions;
    private final SyncNotifier notifier;
    private final JsonMapper json;
    private final Clock clock;
    private final ScheduledExecutorService timeouts = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("ws-auth-timeout").daemon().factory());

    public SyncWebSocketHandler(JwtDecoder jwtDecoder, SessionRepository sessions, SyncNotifier notifier,
                                JsonMapper json, Clock clock) {
        this.jwtDecoder = jwtDecoder;
        this.sessions = sessions;
        this.notifier = notifier;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        session.getAttributes().put(SOCKET, new ConcurrentWebSocketSessionDecorator(session, 5_000, 64 * 1024));
        timeouts.schedule(() -> {
            if (!Boolean.TRUE.equals(session.getAttributes().get(AUTHED))) close(session, UNAUTHORIZED);
        }, 5, TimeUnit.SECONDS);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        WebSocketSession socket = (WebSocketSession) session.getAttributes().get(SOCKET);
        JsonNode msg;
        try {
            msg = json.readTree(message.getPayload());
        } catch (RuntimeException e) {
            close(session, CloseStatus.BAD_DATA);
            return;
        }
        switch (msg.path("type").asString("")) {
            case "auth" -> authenticate(session, socket, msg.path("accessToken").asString(""));
            case "ping" -> socket.sendMessage(new TextMessage("{\"type\":\"pong\"}"));
            default -> {
                // nieznane wiadomości ignorujemy (zgodność z przyszłymi wersjami)
            }
        }
    }

    private void authenticate(WebSocketSession session, WebSocketSession socket, String token) throws IOException {
        if (Boolean.TRUE.equals(session.getAttributes().get(AUTHED))) return;
        try {
            Jwt jwt = jwtDecoder.decode(token);
            UUID userId = UUID.fromString(jwt.getSubject());
            UUID sessionId = UUID.fromString(jwt.getClaimAsString("sid"));
            if (!sessions.isActive(sessionId, clock.instant())) throw new JwtException("session revoked");
            notifier.register(socket, userId, sessionId);
            session.getAttributes().put(AUTHED, true);
            socket.sendMessage(new TextMessage("{\"type\":\"ready\"}"));
        } catch (JwtException | IllegalArgumentException | NullPointerException e) {
            close(session, UNAUTHORIZED);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        WebSocketSession socket = (WebSocketSession) session.getAttributes().get(SOCKET);
        if (socket != null) notifier.unregister(socket);
    }

    private static void close(WebSocketSession session, CloseStatus status) {
        try {
            if (session.isOpen()) session.close(status);
        } catch (IOException ignored) {
            // połączenie i tak jest zamykane
        }
    }

    @PreDestroy
    void shutdown() {
        timeouts.shutdownNow();
    }
}
