package app.mindspen.server.user;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import app.mindspen.server.security.Caller;

/** Konta użytkowników — tylko dla administratora. */
@RestController
@RequestMapping("/api/v1/users")
public class UsersController {

    private static final Logger log = LoggerFactory.getLogger(UsersController.class);

    private final UserRepository users;
    private final UserAccounts accounts;
    private final PasswordResets resets;

    public UsersController(UserRepository users, UserAccounts accounts, PasswordResets resets) {
        this.users = users;
        this.accounts = accounts;
        this.resets = resets;
    }

    @GetMapping
    List<UserDto> list(@AuthenticationPrincipal Jwt jwt) {
        users.requireAdmin(Caller.from(jwt).userId());
        return users.list().stream().map(UserRepository.UserRow::toDto).toList();
    }

    /** Konto założone od ręki, bez zaproszenia i bez wysyłania poczty; hasło administrator przekazuje sam. */
    public record CreateUserRequest(
            @NotBlank @Size(max = 100) String displayName,
            @NotBlank @Email @Size(max = 254) String email,
            @NotNull @Size(min = 10, max = 200) String password) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    UserDto create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody CreateUserRequest req) {
        UUID admin = Caller.from(jwt).userId();
        users.requireAdmin(admin);
        UserRepository.UserRow user = accounts.create(req.email(), req.password(), req.displayName(), "member");
        log.info("Administrator {} założył konto {}", admin, user.id());
        return user.toDto();
    }

    /** Link, z którego ta osoba ustawi nowe hasło bez podawania starego. */
    @PostMapping("/{userId}/password-reset")
    @ResponseStatus(HttpStatus.CREATED)
    PasswordResets.Link createPasswordReset(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID userId) {
        UUID admin = Caller.from(jwt).userId();
        users.requireAdmin(admin);
        return resets.create(admin, userId);
    }
}
