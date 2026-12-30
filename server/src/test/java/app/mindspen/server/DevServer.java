package app.mindspen.server;

import java.nio.file.Files;
import java.nio.file.Path;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import app.mindspen.server.support.FakeSmtp;

/**
 * Serwer deweloperski z wbudowanym PostgreSQL — bez Dockera i bez instalowania bazy.
 * Uruchomienie: {@code ./gradlew bootTestRun} (port 8080, dane w server/.dev-db).
 *
 * Konto administratora tworzone przy pierwszym starcie (tylko do lokalnego developmentu):
 * e-mail i hasło poniżej, chyba że ustawisz ADMIN_EMAIL / ADMIN_PASSWORD.
 */
public final class DevServer {

    static final String DEV_ADMIN_EMAIL = "admin@mindspen.local";
    static final String DEV_ADMIN_PASSWORD = "dev-haslo-admina";
    /** Stały klucz tylko dla developmentu — tokeny przeżywają restart serwera. */
    static final String DEV_JWT_SECRET = "ZGV2LXR5bGtvLWRvLWxva2FsbmVnby1kZXZlbG9wbWVudHU=";

    private DevServer() {
    }

    public static void main(String[] args) throws Exception {
        Path dataDir = Path.of(".dev-db").toAbsolutePath();
        boolean fresh = !Files.exists(dataDir.resolve("PG_VERSION"));
        EmbeddedPostgres pg = EmbeddedPostgres.builder()
                .setDataDirectory(dataDir)
                .setCleanDataDirectory(false)
                .setPort(54329)
                .start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                pg.close();
            } catch (Exception ignored) {
                // zamykanie przy wyjściu
            }
        }));

        System.setProperty("spring.datasource.url", pg.getJdbcUrl("postgres", "postgres"));
        System.setProperty("spring.datasource.username", "postgres");
        System.setProperty("spring.datasource.password", "");
        setDefault("mindspen.jwt-secret", "JWT_SECRET", DEV_JWT_SECRET);
        setDefault("mindspen.cookie-secure", "COOKIE_SECURE", "false");
        setDefault("mindspen.admin.email", "ADMIN_EMAIL", DEV_ADMIN_EMAIL);
        setDefault("mindspen.admin.password", "ADMIN_PASSWORD", DEV_ADMIN_PASSWORD);
        setDefault("mindspen.blobs.dir", "BLOBS_DIR", Path.of(".dev-blobs").toAbsolutePath().toString());

        // Poczta: nigdzie nie wychodzi, treść widać w konsoli. Własna skrzynka: ustaw SMTP_HOST itd.
        if (System.getenv("SMTP_HOST") == null) {
            FakeSmtp smtp = new FakeSmtp();
            System.setProperty("mindspen.mail.host", "localhost");
            System.setProperty("mindspen.mail.port", String.valueOf(smtp.port()));
            System.setProperty("mindspen.mail.security", "none");
            System.setProperty("mindspen.mail.from", "dev@mindspen.local");
            Thread.startVirtualThread(() -> print(smtp));
        }

        System.out.println("Wbudowany PostgreSQL: " + dataDir + (fresh ? " (nowa baza)" : ""));
        SpringApplication.run(MindsPenApplication.class, args);
    }

    private static void print(FakeSmtp smtp) {
        try {
            while (true) {
                FakeSmtp.Mail m = smtp.next(Long.MAX_VALUE);
                if (m != null) LoggerFactory.getLogger(DevServer.class).info("[mail] Do: {}\n[mail] Temat: {}\n{}", m.to(), m.subject(), m.text());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void setDefault(String property, String env, String value) {
        if (System.getenv(env) == null && System.getProperty(property) == null) System.setProperty(property, value);
    }
}
