package app.mindspen.server.user;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import app.mindspen.server.security.Caller;

/** Konta użytkowników — tylko dla administratora. */
@RestController
@RequestMapping("/api/v1/users")
public class UsersController {

    private final UserRepository users;
    private final PasswordResets resets;

    public UsersController(UserRepository users, PasswordResets resets) {
        this.users = users;
        this.resets = resets;
    }

    @GetMapping
    List<UserDto> list(@AuthenticationPrincipal Jwt jwt) {
        users.requireAdmin(Caller.from(jwt).userId());
        return users.list().stream().map(UserRepository.UserRow::toDto).toList();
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
