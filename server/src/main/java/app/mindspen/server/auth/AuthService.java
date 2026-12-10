package app.mindspen.server.auth;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import app.mindspen.server.config.MindsPenProperties;
import app.mindspen.server.error.ApiException;
import app.mindspen.server.invite.InviteRepository;
import app.mindspen.server.user.UserAccounts;
import app.mindspen.server.user.UserRepository;
import app.mindspen.server.util.UuidV7;

/** Logowanie, rejestracja z zaproszeniem i rotacja refresh tokenów. */
@Service
public class AuthService {

    /** Wynik logowania: odpowiedź + refresh token (dla web trafia do ciasteczka, nie do JSON). */
    public record Issued(AuthDtos.TokenResponse response, String refreshToken, String client) {
    }

    private final UserRepository users;
    private final SessionRepository sessions;
    private final InviteRepository invites;
    private final UserAccounts accounts;
    private final PasswordEncoder passwords;
    private final Tokens tokens;
    private final MindsPenProperties props;
    private final Clock clock;
    /** Porównanie z tym skrótem, gdy konto nie istnieje — żeby czas odpowiedzi nie zdradzał adresów. */
    private final String dummyHash;

    public AuthService(UserRepository users, SessionRepository sessions, InviteRepository invites, UserAccounts accounts,
                       PasswordEncoder passwords, Tokens tokens, MindsPenProperties props, Clock clock) {
        this.users = users;
        this.sessions = sessions;
        this.invites = invites;
        this.accounts = accounts;
        this.passwords = passwords;
        this.tokens = tokens;
        this.props = props;
        this.clock = clock;
        this.dummyHash = passwords.encode("dummy-password-for-timing");
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    @Transactional
    public Issued login(AuthDtos.LoginRequest req) {
        Optional<UserRepository.UserRow> user = users.findByEmail(UserAccounts.normalizeEmail(req.email()));
        boolean ok = passwords.matches(req.password(), user.map(UserRepository.UserRow::passwordHash).orElse(dummyHash));
        if (user.isEmpty() || !ok) throw ApiException.unauthorized("invalid_credentials", "Nieprawidłowy e-mail lub hasło");
        return openSession(user.get(), req.client(), req.deviceName());
    }

    @Transactional
    public Issued register(AuthDtos.RegisterRequest req) {
        Instant now = now();
        InviteRepository.InviteRow invite = invites.lockByTokenHash(Tokens.hash(req.inviteToken()))
                .filter(i -> i.isUsable(now))
                .orElseThrow(() -> ApiException.badRequest("invite_invalid", "Zaproszenie jest nieważne lub wykorzystane"));
        String email = UserAccounts.normalizeEmail(req.email());
        if (invite.email() != null && !invite.email().equals(email)) {
            throw ApiException.badRequest("invite_invalid", "Zaproszenie jest na inny adres e-mail");
        }
        UserRepository.UserRow user = accounts.create(email, req.password(), req.displayName(), "member");
        invites.markUsed(invite.id(), user.id(), now);
        return openSession(user, req.client(), req.deviceName());
    }

    /**
     * Wymiana refresh tokenu na nową parę. Ponowne użycie starego tokenu oznacza, że ktoś go przejął —
     * wtedy kończymy całą sesję.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public Issued refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw ApiException.unauthorized("session_revoked", "Brak refresh tokenu — zaloguj się ponownie");
        }
        Instant now = now();
        byte[] hash = Tokens.hash(refreshToken);
        Optional<SessionRepository.SessionRow> found = sessions.findByRefreshHash(hash);
        if (found.isEmpty()) {
            sessions.findByPreviousRefreshHash(hash).ifPresent(s -> sessions.revoke(s.id(), s.userId(), now));
            throw ApiException.unauthorized("session_revoked", "Sesja zakończona — zaloguj się ponownie");
        }
        SessionRepository.SessionRow session = found.get();
        if (!session.isActive(now)) throw ApiException.unauthorized("session_revoked", "Sesja zakończona — zaloguj się ponownie");
        UserRepository.UserRow user = users.findById(session.userId()).orElseThrow();

        String next = Tokens.random(32);
        Instant refreshExpires = now.plus(props.refreshTokenTtl());
        sessions.rotate(session.id(), Tokens.hash(next), hash, now, refreshExpires);
        return issued(user, session.id(), session.client(), next, refreshExpires, now);
    }

    @Transactional
    public void logout(UUID userId, UUID sessionId) {
        sessions.revoke(sessionId, userId, now());
    }

    public List<AuthDtos.SessionDto> listSessions(UUID userId, UUID currentSession) {
        return sessions.listActive(userId, now()).stream()
                .map(s -> new AuthDtos.SessionDto(s.id(), s.client(), s.deviceName(), s.createdAt(), s.lastUsedAt(),
                        s.id().equals(currentSession)))
                .toList();
    }

    @Transactional
    public void revokeSession(UUID userId, UUID sessionId) {
        if (!sessions.revoke(sessionId, userId, now())) throw ApiException.notFound();
    }

    private Issued openSession(UserRepository.UserRow user, String client, String deviceName) {
        Instant now = now();
        UUID sessionId = UuidV7.next(now);
        String refresh = Tokens.random(32);
        Instant refreshExpires = now.plus(props.refreshTokenTtl());
        sessions.create(new SessionRepository.SessionRow(sessionId, user.id(), client, deviceName.trim(), now, now,
                refreshExpires, null), Tokens.hash(refresh));
        return issued(user, sessionId, client, refresh, refreshExpires, now);
    }

    private Issued issued(UserRepository.UserRow user, UUID sessionId, String client, String refresh,
                          Instant refreshExpires, Instant now) {
        Tokens.AccessToken access = tokens.access(user.id(), sessionId, now);
        boolean web = "web".equals(client);
        AuthDtos.TokenResponse body = new AuthDtos.TokenResponse(access.value(), access.expiresAt(),
                web ? null : refresh, refreshExpires, sessionId, user.toDto());
        return new Issued(body, refresh, client);
    }
}
