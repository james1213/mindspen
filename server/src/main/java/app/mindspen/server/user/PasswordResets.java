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
import app.mindspen.server.mail.Mailer;
import app.mindspen.server.mail.Mails;

/**
 * Nowe hasło bez znajomości starego, z jednorazowego linku. Użytkownik dostaje go mailem („Nie pamiętam hasła”) albo od
 * administratora, który tworzy go i sam przekazuje. Token jest w linku po „#”, więc nie trafia do logów serwera ani nginx.
 */
@Service
public class PasswordResets {

    /** Link od administratora: zanim ktoś go otworzy, może minąć trochę czasu. */
    static final Duration VALID = Duration.ofDays(3);
    static final Duration MAIL_VALID = Duration.ofHours(1);

    private static final Logger log = LoggerFactory.getLogger(PasswordResets.class);

    public record Link(String url, Instant expiresAt) {
    }

    /** Czyje hasło ustawi link; `valid = false` — nieważny, wykorzystany albo cofnięty. */
    public record Check(boolean valid, String email, Instant expiresAt) {
    }

    private final JdbcClient jdbc;
    private final UserRepository users;
    private final SessionRepository sessions;
    private final PasswordEncoder passwords;
    private final MindsPenProperties props;
    private final Mailer mailer;
    private final Clock clock;

    public PasswordResets(JdbcClient jdbc, UserRepository users, SessionRepository sessions, PasswordEncoder passwords,
                          MindsPenProperties props, Mailer mailer, Clock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.sessions = sessions;
        this.passwords = passwords;
        this.props = props;
        this.mailer = mailer;
        this.clock = clock;
    }

    @Transactional
    public Link create(UUID adminId, UUID userId) {
        if (users.findById(userId).isEmpty()) throw ApiException.notFound();
        jdbc.sql("delete from password_resets where user_id = ?").param(userId).update(); // nowy zastępuje poprzednie
        Link link = insert(userId, adminId, VALID);
        log.info("Administrator {} utworzył link do zmiany hasła użytkownika {}", adminId, userId);
        return link;
    }

    /**
     * Wysyła link na adres konta, jeśli takie jest. Całość po odpowiedzi do klienta: czas odpowiedzi nie zdradza, czy
     * konto istnieje. Wcześniejsze linki zostają ważne — patrz V6__mail.sql.
     */
    public void mailLink(String address) {
        mailer.requireEnabled();
        mailer.inBackground(() -> users.findByEmail(UserAccounts.normalizeEmail(address)).ifPresent(user -> {
            Link link = insert(user.id(), user.id(), MAIL_VALID);
            mailer.send(Mails.passwordReset(user.email(), link.url(), MAIL_VALID));
        }));
    }

    private Link insert(UUID userId, UUID createdBy, Duration valid) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Instant expiresAt = now.plus(valid);
        String token = Tokens.random(32);
        jdbc.sql("insert into password_resets (user_id, token_hash, created_by, created_at, expires_at) values (?, ?, ?, ?, ?)")
                .params(userId, Tokens.hash(token), createdBy, now.atOffset(ZoneOffset.UTC), expiresAt.atOffset(ZoneOffset.UTC))
                .update();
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
