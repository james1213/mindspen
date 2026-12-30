package app.mindspen.server.system;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import app.mindspen.server.mail.Mailer;

@RestController
public class HealthController {

    private static final String VERSION = HealthController.class.getPackage().getImplementationVersion();

    private final Mailer mailer;

    public HealthController(Mailer mailer) {
        this.mailer = mailer;
    }

    /** `mail` — czy serwer wysyła pocztę; od tego zależy, co pokazują ekrany logowania i zaproszeń. */
    @GetMapping("/api/v1/health")
    Map<String, Object> health() {
        return Map.of("status", "ok", "version", VERSION == null ? "dev" : VERSION, "mail", mailer.enabled());
    }
}
