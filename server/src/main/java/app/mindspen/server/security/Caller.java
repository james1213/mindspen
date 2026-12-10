package app.mindspen.server.security;

import java.util.UUID;

import org.springframework.security.oauth2.jwt.Jwt;

/** Zalogowany użytkownik i sesja urządzenia — z access tokenu. */
public record Caller(UUID userId, UUID sessionId) {

    public static Caller from(Jwt jwt) {
        return new Caller(UUID.fromString(jwt.getSubject()), UUID.fromString(jwt.getClaimAsString("sid")));
    }
}
