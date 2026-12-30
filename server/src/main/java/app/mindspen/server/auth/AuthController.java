package app.mindspen.server.auth;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import app.mindspen.server.config.MindsPenProperties;
import app.mindspen.server.security.Caller;
import app.mindspen.server.security.RateLimiter;
import app.mindspen.server.user.PasswordResets;
import app.mindspen.server.user.UserAccounts;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    static final String REFRESH_COOKIE = "refresh_token";
    private static final String COOKIE_PATH = "/api/v1/auth";
    /** Tyle wiadomości na jeden adres (albo z jednego zaproszenia) w oknie RateLimiter. */
    private static final int MAX_MAILS = 5;

    private final AuthService auth;
    private final PasswordResets resets;
    private final EmailCodes emailCodes;
    private final RateLimiter rateLimiter;
    private final MindsPenProperties props;

    public AuthController(AuthService auth, PasswordResets resets, EmailCodes emailCodes, RateLimiter rateLimiter,
                          MindsPenProperties props) {
        this.auth = auth;
        this.resets = resets;
        this.emailCodes = emailCodes;
        this.rateLimiter = rateLimiter;
        this.props = props;
    }

    @PostMapping("/login")
    ResponseEntity<AuthDtos.TokenResponse> login(@Valid @RequestBody AuthDtos.LoginRequest req, HttpServletRequest http) {
        rateLimiter.check("login:" + http.getRemoteAddr() + ":" + UserAccounts.normalizeEmail(req.email()));
        return respond(HttpStatus.OK, auth.login(req));
    }

    @PostMapping("/register")
    ResponseEntity<AuthDtos.TokenResponse> register(@Valid @RequestBody AuthDtos.RegisterRequest req, HttpServletRequest http) {
        rateLimiter.check("register:" + http.getRemoteAddr());
        emailCodes.requireConfirmed(req);
        return respond(HttpStatus.CREATED, auth.register(req));
    }

    /** Wysyła na podany adres kod, który trzeba podać przy zakładaniu konta. */
    @PostMapping("/register/code")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void sendEmailCode(@Valid @RequestBody AuthDtos.EmailCodeRequest req, HttpServletRequest http) {
        rateLimiter.check("register-code:" + http.getRemoteAddr());
        rateLimiter.check("register-code-invite:" + req.inviteToken(), MAX_MAILS);
        emailCodes.send(req.inviteToken(), req.email());
    }

    @PostMapping("/refresh")
    ResponseEntity<AuthDtos.TokenResponse> refresh(@RequestBody(required = false) AuthDtos.RefreshRequest req,
                                                   @CookieValue(name = REFRESH_COOKIE, required = false) String cookie) {
        String token = req != null && req.refreshToken() != null ? req.refreshToken() : cookie;
        return respond(HttpStatus.OK, auth.refresh(token));
    }

    /** „Nie pamiętam hasła”: wysyła link, jeśli jest takie konto. Odpowiedź jest zawsze taka sama, żeby nie zdradzać kont. */
    @PostMapping("/password-reset/request")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void requestPasswordReset(@Valid @RequestBody AuthDtos.ResetMailRequest req, HttpServletRequest http) {
        rateLimiter.check("reset-mail:" + http.getRemoteAddr());
        rateLimiter.check("reset-mail-to:" + UserAccounts.normalizeEmail(req.email()), MAX_MAILS);
        resets.mailLink(req.email());
    }

    /** Czy link do zmiany hasła jest ważny i na czyje konto (ekran nowego hasła). */
    @PostMapping("/password-reset/check")
    PasswordResets.Check checkPasswordReset(@Valid @RequestBody AuthDtos.ResetCheckRequest req, HttpServletRequest http) {
        rateLimiter.check("reset-check:" + http.getRemoteAddr());
        return resets.check(req.token());
    }

    /** Nowe hasło z linku (z wiadomości albo od administratora); kończy wszystkie sesje tej osoby. */
    @PostMapping("/password-reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void resetPassword(@Valid @RequestBody AuthDtos.ResetPasswordRequest req, HttpServletRequest http) {
        rateLimiter.check("reset:" + http.getRemoteAddr());
        resets.use(req.token(), req.newPassword());
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@AuthenticationPrincipal Jwt jwt) {
        Caller caller = Caller.from(jwt);
        auth.logout(caller.userId(), caller.sessionId());
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString()).build();
    }

    @GetMapping("/sessions")
    List<AuthDtos.SessionDto> sessions(@AuthenticationPrincipal Jwt jwt) {
        Caller caller = Caller.from(jwt);
        return auth.listSessions(caller.userId(), caller.sessionId());
    }

    @DeleteMapping("/sessions/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revokeSession(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID sessionId) {
        auth.revokeSession(Caller.from(jwt).userId(), sessionId);
    }

    private ResponseEntity<AuthDtos.TokenResponse> respond(HttpStatus status, AuthService.Issued issued) {
        ResponseEntity.BodyBuilder b = ResponseEntity.status(status);
        if ("web".equals(issued.client())) {
            b.header(HttpHeaders.SET_COOKIE, cookie(issued.refreshToken(), props.refreshTokenTtl()).toString());
        }
        return b.body(issued.response());
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true)
                .secure(props.cookieSecure())
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build();
    }
}
