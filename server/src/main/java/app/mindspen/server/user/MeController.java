package app.mindspen.server.user;

import java.time.Clock;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import app.mindspen.server.auth.SessionRepository;
import app.mindspen.server.security.Caller;
import app.mindspen.server.security.RateLimiter;

@RestController
@RequestMapping("/api/v1/me")
public class MeController {

    public record UpdateMeRequest(@Size(min = 1, max = 100) String displayName) {
    }

    public record ChangePasswordRequest(@NotNull @Size(max = 200) String currentPassword,
                                        @NotNull @Size(min = 10, max = 200) String newPassword) {
    }

    public record EraseDataRequest(@NotNull @Size(max = 200) String password) {
    }

    private final UserRepository users;
    private final UserAccounts accounts;
    private final SessionRepository sessions;
    private final RateLimiter rateLimiter;
    private final Clock clock;

    public MeController(UserRepository users, UserAccounts accounts, SessionRepository sessions, RateLimiter rateLimiter, Clock clock) {
        this.users = users;
        this.accounts = accounts;
        this.sessions = sessions;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
    }

    @GetMapping
    UserDto me(@AuthenticationPrincipal Jwt jwt) {
        return users.findById(Caller.from(jwt).userId()).orElseThrow().toDto();
    }

    @PatchMapping
    UserDto update(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody UpdateMeRequest req) {
        if (req.displayName() == null) return me(jwt);
        return accounts.rename(Caller.from(jwt).userId(), req.displayName()).toDto();
    }

    /** Zmiana hasła kończy wszystkie inne sesje (urządzenia). */
    @PostMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changePassword(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ChangePasswordRequest req) {
        Caller caller = Caller.from(jwt);
        accounts.changePassword(caller.userId(), req.currentPassword(), req.newPassword());
        sessions.revokeAllExcept(caller.userId(), caller.sessionId(), clock.instant());
    }

    /** Usuwa na zawsze wszystkie notatki i notatniki zalogowanej osoby. Hasło — bo tego nie da się cofnąć. */
    @PostMapping("/erase")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void eraseData(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody EraseDataRequest req) {
        Caller caller = Caller.from(jwt);
        rateLimiter.check("erase:" + caller.userId());
        accounts.eraseData(caller.userId(), req.password());
    }
}
