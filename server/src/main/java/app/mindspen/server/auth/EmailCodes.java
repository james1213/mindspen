package app.mindspen.server.auth;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import app.mindspen.server.error.ApiException;
import app.mindspen.server.invite.InviteRepository;
import app.mindspen.server.mail.Mailer;
import app.mindspen.server.mail.Mails;
import app.mindspen.server.user.UserAccounts;
import app.mindspen.server.user.UserRepository;

/**
 * Potwierdzenie adresu e-mail przy zakładaniu konta: kod z wiadomości wpisany w formularzu. Konto powstaje dopiero
 * z dobrym kodem, więc nie ma kont z cudzym albo błędnie wpisanym adresem — a na ten adres przychodzi link do nowego hasła.
 */
@Service
public class EmailCodes {

    static final Duration VALID = Duration.ofMinutes(15);
    /** Tyle prób na jeden kod; potem trzeba poprosić o nowy (te też mają limit). */
    static final int MAX_ATTEMPTS = 5;

    private final JdbcClient jdbc;
    private final InviteRepository invites;
    private final UserRepository users;
    private final Mailer mailer;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public EmailCodes(JdbcClient jdbc, InviteRepository invites, UserRepository users, Mailer mailer, Clock clock) {
        this.jdbc = jdbc;
        this.invites = invites;
        this.users = users;
        this.mailer = mailer;
        this.clock = clock;
    }

    /** Czy przy tym zaproszeniu trzeba wpisać kod: nie, gdy przyszło mailem (link z wiadomości to dowód) albo serwer nie wysyła poczty. */
    public boolean required(InviteRepository.InviteRow invite) {
        return mailer.enabled() && !invite.openedFromMail();
    }

    /** Wysyła nowy kod (poprzedni przestaje działać). */
    public void send(String inviteToken, String address) {
        mailer.requireEnabled();
        Instant now = clock.instant();
        String email = UserAccounts.normalizeEmail(address);
        InviteRepository.InviteRow invite = invites.requireUsable(inviteToken, email, now);
        if (users.findByEmail(email).isPresent()) throw ApiException.conflict("email_taken", "Konto z tym adresem e-mail już istnieje");
        String code = "%06d".formatted(random.nextInt(1_000_000));
        jdbc.sql("""
                        insert into email_codes (invite_id, email, code_hash, expires_at) values (?, ?, ?, ?)
                        on conflict (invite_id) do update set email = excluded.email, code_hash = excluded.code_hash,
                                                              attempts = 0, expires_at = excluded.expires_at
                        """)
                .params(invite.id(), email, hash(invite.id(), code), now.plus(VALID).atOffset(ZoneOffset.UTC))
                .update();
        mailer.send(Mails.emailCode(email, code, VALID));
    }

    /** Sprawdza kod przed założeniem konta. Poza transakcją rejestracji: nieudana próba ma zostać policzona. */
    public void requireConfirmed(AuthDtos.RegisterRequest req) {
        Instant now = clock.instant();
        String email = UserAccounts.normalizeEmail(req.email());
        InviteRepository.InviteRow invite = invites.requireUsable(req.inviteToken(), email, now);
        if (!required(invite)) return;
        if (req.emailCode() == null) {
            throw ApiException.badRequest("email_code_required",
                    "Potwierdź adres e-mail kodem z wiadomości. Jeśli nie ma gdzie go wpisać, zaktualizuj aplikację.");
        }
        boolean ok = jdbc.sql("""
                        update email_codes set attempts = attempts + 1
                        where invite_id = ? and email = ? and expires_at > ? and attempts < ? returning code_hash
                        """)
                .params(invite.id(), email, now.atOffset(ZoneOffset.UTC), MAX_ATTEMPTS)
                .query(byte[].class).optional()
                .map(h -> MessageDigest.isEqual(h, hash(invite.id(), req.emailCode())))
                .orElse(false);
        if (!ok) throw ApiException.badRequest("email_code_invalid", "Kod jest nieprawidłowy albo wygasł");
    }

    private static byte[] hash(UUID inviteId, String code) {
        return Tokens.hash(inviteId + ":" + code);
    }
}
