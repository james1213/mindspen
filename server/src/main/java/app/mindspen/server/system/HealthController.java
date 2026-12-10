package app.mindspen.server.system;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {

    private static final String VERSION = HealthController.class.getPackage().getImplementationVersion();

    @GetMapping("/api/v1/health")
    Map<String, String> health() {
        return Map.of("status", "ok", "version", VERSION == null ? "dev" : VERSION);
    }
}
