package app.mindspen.server.sync.ws;

import java.io.IOException;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import app.mindspen.server.auth.SessionRepository;
import app.mindspen.server.auth.SessionsRevokedEvent;
import app.mindspen.server.sync.SyncWriteEvent;

/**
 * Powiadamia podłączonych klientów, że pojawiły się zmiany widoczne dla nich ({"type":"changed","cursor":N}).
 * Po każdym zatwierdzonym zapisie (z opóźnieniem ~200 ms, żeby zebrać serię zapisów) sprawdza dla każdego
 * połączenia, czy jest coś nowego po ostatnio zgłoszonym kursorze. Dane klient pobiera zawsze przez /sync/changes.
 */
@Component
public class SyncNotifier {

    private static final Logger log = LoggerFactory.getLogger(SyncNotifier.class);
    private static final long DEBOUNCE_MS = 200;

    record Connection(WebSocketSession socket, UUID userId, UUID sessionId, AtomicLong cursor) {
    }

    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("sync-notifier").daemon().factory());
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private final JdbcClient jdbc;
    private final SessionRepository sessions;
    private final Clock clock;

    public SyncNotifier(JdbcClient jdbc, SessionRepository sessions, Clock clock) {
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.clock = clock;
    }

    /** Rejestruje uwierzytelnione połączenie; zgłaszamy tylko zmiany nowsze niż obecny stan bazy. */
    public void register(WebSocketSession socket, UUID userId, UUID sessionId) {
        long current = jdbc.sql("select case when is_called then last_value else 0 end from sync_seq")
                .query(Long.class).single();
        connections.put(socket.getId(), new Connection(socket, userId, sessionId, new AtomicLong(current)));
    }

    public void unregister(WebSocketSession socket) {
        connections.remove(socket.getId());
    }

    public int connectionCount() {
        return connections.size();
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onWrite(SyncWriteEvent event) {
        checkSoon();
    }

    /** Zakończona sesja traci kanał od razu — urządzenie wyloguje się, zamiast czekać na następny kontakt z serwerem. */
    @TransactionalEventListener(fallbackExecution = true)
    public void onSessionsRevoked(SessionsRevokedEvent event) {
        checkSoon();
    }

    private void checkSoon() {
        if (!connections.isEmpty() && scheduled.compareAndSet(false, true)) {
            scheduler.schedule(this::check, DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        }
    }

    void check() {
        scheduled.set(false);
        for (Connection c : connections.values()) {
            try {
                if (!sessions.isActive(c.sessionId(), clock.instant())) {
                    c.socket().close(new CloseStatus(4401, "session_revoked"));
                    unregister(c.socket());
                    continue;
                }
                Long latest = latestVisibleSeq(c.userId(), c.cursor().get());
                if (latest != null) {
                    c.cursor().set(latest);
                    c.socket().sendMessage(new TextMessage("{\"type\":\"changed\",\"cursor\":" + latest + "}"));
                }
            } catch (IOException | RuntimeException e) {
                log.debug("Nie udało się powiadomić połączenia {}", c.socket().getId(), e);
                unregister(c.socket());
            }
        }
    }

    private Long latestVisibleSeq(UUID userId, long after) {
        return jdbc.sql("""
                        select greatest(
                            (select max(r.seq) from records r
                             where r.seq > ? and (
                                 r.scope_notebook_id in (
                                     select m.scope_notebook_id from records m
                                     where m.entity = 'notebookMember' and m.member_user_id = ? and not m.deleted)
                                 or r.owner_id = ?
                                 or (r.entity in ('notebookMember', 'noteMember') and r.member_user_id = ?)
                                 or (r.entity in ('note', 'block', 'attachment') and coalesce(r.note_id, r.id) in (
                                     select nm.note_id from records nm
                                     where nm.entity = 'noteMember' and nm.member_user_id = ? and not nm.deleted)))),
                            (select max(seq) from revocations where user_id = ? and seq > ?))
                        """)
                .params(after, userId, userId, userId, userId, userId, after)
                .query(Long.class)
                .optional()
                .orElse(null);
    }

    @PreDestroy
    void shutdown() {
        scheduler.shutdownNow();
    }
}
