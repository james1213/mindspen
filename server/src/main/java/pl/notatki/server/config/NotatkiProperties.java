package pl.notatki.server.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Ustawienia aplikacji (prefiks `notatki` w application.yml / zmienne środowiskowe). */
@ConfigurationProperties("notatki")
public record NotatkiProperties(
        String publicUrl,
        String jwtSecret,
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        boolean cookieSecure,
        Admin admin) {

    public record Admin(String email, String password, String displayName) {
    }
}
