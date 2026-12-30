package app.mindspen.server.invite;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import app.mindspen.server.auth.EmailCodes;
import app.mindspen.server.auth.Tokens;
import app.mindspen.server.config.MindsPenProperties;
import app.mindspen.server.error.ApiException;
import app.mindspen.server.mail.Mailer;
import app.mindspen.server.mail.Mails;
import app.mindspen.server.security.Caller;
import app.mindspen.server.security.RateLimiter;
import app.mindspen.server.user.UserAccounts;
import app.mindspen.server.user.UserRepository;
import app.mindspen.server.util.UuidV7;

@RestController
@RequestMapping("/api/v1/invites")
public class InviteController {

    private final InviteRepository invites;
    private final UserRepository users;
    private final MindsPenProperties props;
    private final RateLimiter rateLimiter;
    private final Mailer mailer;
    private final EmailCodes emailCodes;
    private final Clock clock;

    public InviteController(InviteRepository invites, UserRepository users, MindsPenProperties props,
                            RateLimiter rateLimiter, Mailer mailer, EmailCodes emailCodes, Clock clock) {
        this.invites = invites;
        this.users = users;
        this.props = props;
        this.rateLimiter = rateLimiter;
        this.mailer = mailer;
        this.emailCodes = emailCodes;
        this.clock = clock;
    }

    @GetMapping
    List<InviteDtos.InviteDto> list(@AuthenticationPrincipal Jwt jwt) {
        requireAdmin(jwt);
        return invites.list().stream().map(InviteRepository.InviteRow::toDto).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    InviteDtos.InviteCreated create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody InviteDtos.CreateInviteRequest req) {
        UUID adminId = requireAdmin(jwt);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        int days = req.expiresInDays() == null ? 7 : req.expiresInDays();
        String email = req.email() == null || req.email().isBlank() ? null : UserAccounts.normalizeEmail(req.email());
        boolean send = Boolean.TRUE.equals(req.sendMail());
        if (send) {
            mailer.requireEnabled();
            if (email == null) throw ApiException.badRequest("validation_failed", "Podaj adres e-mail");
        }
        InviteRepository.InviteRow row = new InviteRepository.InviteRow(UuidV7.next(now), email, adminId, now,
                now.plus(Duration.ofDays(days)), null, null, null, false);
        String token = Tokens.random(24);
        String mailToken = send ? Tokens.random(24) : null;
        invites.insert(row, Tokens.hash(token), send ? Tokens.hash(mailToken) : null);
        // Nieudana wysyłka nie jest błędem: zaproszenie istnieje, a administrator dostaje link do przekazania samodzielnie
        Instant mailedAt = send && mail(row, mailToken) ? now : null;
        InviteDtos.InviteDto dto = new InviteDtos.InviteDto(row.id(), email, now, row.expiresAt(), null, null, mailedAt);
        return new InviteDtos.InviteCreated(dto, token, url(token));
    }

    private boolean mail(InviteRepository.InviteRow invite, String token) {
        String inviter = users.findById(invite.createdBy()).orElseThrow().displayName();
        try {
            mailer.send(Mails.invite(invite.email(), inviter, url(token), invite.expiresAt()));
        } catch (ApiException e) {
            return false; // przyczyna jest w logu
        }
        invites.markMailed(invite.id(), invite.createdAt());
        return true;
    }

    private String url(String token) {
        return props.publicUrl().replaceAll("/+$", "") + "/register?invite=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    @DeleteMapping("/{inviteId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID inviteId) {
        requireAdmin(jwt);
        if (!invites.delete(inviteId)) throw ApiException.notFound();
    }

    @GetMapping("/check/{token}")
    InviteDtos.InviteCheck check(@PathVariable String token, HttpServletRequest request) {
        rateLimiter.check("invite-check:" + request.getRemoteAddr());
        return invites.findByTokenHash(Tokens.hash(token))
                .filter(i -> i.isUsable(clock.instant()))
                .map(i -> new InviteDtos.InviteCheck(true, i.email(), i.expiresAt(), emailCodes.required(i)))
                .orElse(new InviteDtos.InviteCheck(false, null, null, false));
    }

    private UUID requireAdmin(Jwt jwt) {
        UUID userId = Caller.from(jwt).userId();
        users.requireAdmin(userId);
        return userId;
    }
}
