package app.mindspen.server.user;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import app.mindspen.server.auth.SessionRepository;
import app.mindspen.server.auth.Tokens;
import app.mindspen.server.config.MindsPenProperties;
import app.mindspen.server.error.ApiException;

/**
 * Nowe hasło bez znajomości starego: administrator tworzy jednorazowy link i sam go przekazuje (serwer nie wysyła
 * poczty). Token jest w linku po „#”, więc nie trafia do logów serwera ani nginx.
 */
@Service
public class PasswordResets {

    static final Duration VALID = Duration.ofDays(3);

    private static final Logger log = LoggerFactory.getLogger(PasswordResets.class);

    public record Link(String url, Instant expiresAt) {
    }

    /** Czyje hasło ustawi link; `valid = false` — nieważny, wykorzystany albo zastąpiony nowszym. */
    public record Check(boolean valid, String email, Instant expiresAt) {
    }

    private final JdbcClient jdbc;
    private final UserRepository users;
    private final SessionRepository sessions;
    private final PasswordEncoder passwords;
    private final MindsPenProperties props;
    private final Clock clock;

    public PasswordResets(JdbcClient jdbc, UserRepository users, SessionRepository sessions, PasswordEncoder passwords,
                          MindsPenProperties props, Clock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.sessions = sessions;
        this.passwords = passwords;
        this.props = props;
        this.clock = clock;
    }

    @Transactional
    public Link create(UUID adminId, UUID userId) {
        if (users.findById(userId).isEmpty()) throw ApiException.notFound();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Instant expiresAt = now.plus(VALID);
        String token = Tokens.random(32);
        jdbc.sql("""
                        insert into password_resets (user_id, token_hash, created_by, created_at, expires_at) values (?, ?, ?, ?, ?)
                        on conflict (user_id) do update set token_hash = excluded.token_hash, created_by = excluded.created_by,
                                                            created_at = excluded.created_at, expires_at = excluded.expires_at
                        """)
                .params(userId, Tokens.hash(token), adminId, now.atOffset(ZoneOffset.UTC), expiresAt.atOffset(ZoneOffset.UTC))
                .update();
        log.info("Administrator {} utworzył link do zmiany hasła użytkownika {}", adminId, userId);
        return new Link(props.publicUrl().replaceAll("/+$", "") + "/reset#" + token, expiresAt);
    }

    public Check check(String token) {
        return jdbc.sql("""
                        select u.email, r.expires_at from password_resets r join users u on u.id = r.user_id
                        where r.token_hash = ? and r.expires_at > ?
                        """)
                .params(Tokens.hash(token), clock.instant().atOffset(ZoneOffset.UTC))
                .query((rs, n) -> new Check(true, rs.getString("email"),
                        rs.getObject("expires_at", java.time.OffsetDateTime.class).toInstant()))
                .optional()
                .orElse(new Check(false, null, null));
    }

    /** Ustawia hasło i kończy wszystkie sesje tej osoby. Token działa raz (usunięcie wiersza rozstrzyga wyścig). */
    @Transactional
    public void use(String token, String newPassword) {
        Instant now = clock.instant();
        Optional<UUID> userId = jdbc.sql("delete from password_resets where token_hash = ? and expires_at > ? returning user_id")
                .params(Tokens.hash(token), now.atOffset(ZoneOffset.UTC)).query(UUID.class).optional();
        UUID user = userId.orElseThrow(() ->
                ApiException.badRequest("reset_invalid", "Link jest nieważny albo został już wykorzystany"));
        users.updatePasswordHash(user, passwords.encode(newPassword));
        sessions.revokeAll(user, now);
        log.info("Użytkownik {} ustawił nowe hasło z linku", user);
    }
}
