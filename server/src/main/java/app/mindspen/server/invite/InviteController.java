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
import app.mindspen.server.auth.Tokens;
import app.mindspen.server.config.MindsPenProperties;
import app.mindspen.server.error.ApiException;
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
    private final Clock clock;

    public InviteController(InviteRepository invites, UserRepository users, MindsPenProperties props,
                            RateLimiter rateLimiter, Clock clock) {
        this.invites = invites;
        this.users = users;
        this.props = props;
        this.rateLimiter = rateLimiter;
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
        InviteRepository.InviteRow row = new InviteRepository.InviteRow(UuidV7.next(now), email, adminId, now,
                now.plus(Duration.ofDays(days)), null, null);
        String token = Tokens.random(24);
        invites.insert(row, Tokens.hash(token));
        String url = props.publicUrl().replaceAll("/+$", "") + "/register?invite="
                + URLEncoder.encode(token, StandardCharsets.UTF_8);
        return new InviteDtos.InviteCreated(row.toDto(), token, url);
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
                .map(i -> new InviteDtos.InviteCheck(true, i.email(), i.expiresAt()))
                .orElse(new InviteDtos.InviteCheck(false, null, null));
    }

    private UUID requireAdmin(Jwt jwt) {
        UUID userId = Caller.from(jwt).userId();
        if (!users.findById(userId).map(u -> u.role().equals("admin")).orElse(false)) throw ApiException.forbidden();
        return userId;
    }
}
