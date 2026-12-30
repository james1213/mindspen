package app.mindspen.server.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/** Ustawienia aplikacji (prefiks `mindspen` w application.yml / zmienne środowiskowe). */
@ConfigurationProperties("mindspen")
public record MindsPenProperties(
        String publicUrl,
        String jwtSecret,
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        boolean cookieSecure,
        Admin admin,
        Blobs blobs,
        Mail mail,
        List<String> corsOrigins) {

    public record Admin(String email, String password, String displayName) {
    }

    public enum MailSecurity { SSL, STARTTLS, NONE }

    /** Skrzynka, z której serwer wysyła wiadomości (SMTP). */
    public record Mail(String host, int port, String username, String password, String from, MailSecurity security) {

        public MailSecurity effectiveSecurity() {
            if (security != null) return security;
            return port == 465 ? MailSecurity.SSL : MailSecurity.STARTTLS;
        }

        @Override
        public String toString() {
            return "Mail[" + host + ":" + port + "]"; // bez hasła
        }
    }

    /** Pliki trzymane na dysku: katalog i limit rozmiaru jednego pliku. */
    public record Blobs(Path dir, DataSize maxSize) {
    }

    /**
     * Adres, spod którego działa aplikacja Windows (Tauri, desktop/). Zawsze dozwolony: tokeny idą w nagłówku,
     * a nie w ciasteczku, więc samo źródło nie daje dostępu do niczego.
     */
    public static final String DESKTOP_ORIGIN = "https://tauri.localhost";

    /** Dozwolone źródła CORS i WebSocket (bez pustych wpisów). */
    public List<String> allowedOrigins() {
        List<String> extra = corsOrigins == null ? List.of() : corsOrigins.stream().filter(s -> !s.isBlank()).toList();
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(publicUrl, DESKTOP_ORIGIN), extra.stream()).distinct().toList();
    }
}
