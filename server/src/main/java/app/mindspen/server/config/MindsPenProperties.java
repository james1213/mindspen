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
        List<String> corsOrigins) {

    public record Admin(String email, String password, String displayName) {
    }

    /** Pliki trzymane na dysku: katalog i limit rozmiaru jednego pliku. */
    public record Blobs(Path dir, DataSize maxSize) {
    }

    /** Dozwolone źródła CORS i WebSocket (bez pustych wpisów). */
    public List<String> allowedOrigins() {
        List<String> extra = corsOrigins == null ? List.of() : corsOrigins.stream().filter(s -> !s.isBlank()).toList();
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(publicUrl), extra.stream()).distinct().toList();
    }
}
