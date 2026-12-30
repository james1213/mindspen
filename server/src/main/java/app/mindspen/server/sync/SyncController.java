package app.mindspen.server.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import app.mindspen.server.error.ApiException;
import app.mindspen.server.security.Caller;

import static app.mindspen.server.sync.Json.F;

@RestController
@RequestMapping("/api/v1/sync")
public class SyncController {

    private static final int MAX_CHANGES = 500;

    private final SyncService sync;

    public SyncController(SyncService sync) {
        this.sync = sync;
    }

    @GetMapping("/changes")
    ObjectNode changes(@AuthenticationPrincipal Jwt jwt,
                       @RequestParam(defaultValue = "0") long cursor,
                       @RequestParam(defaultValue = "500") int limit,
                       @RequestParam(required = false) UUID notebookId,
                       @RequestParam(defaultValue = "false") boolean countRemaining,
                       @RequestParam(defaultValue = "false") boolean noteSharing) {
        if (cursor < 0 || limit < 1 || limit > 1000) {
            throw ApiException.badRequest("validation_failed", "cursor >= 0, limit 1–1000");
        }
        return sync.changes(Caller.from(jwt), cursor, limit, notebookId, countRemaining, noteSharing);
    }

    @PostMapping("/push")
    ObjectNode push(@AuthenticationPrincipal Jwt jwt, @RequestBody JsonNode body) {
        List<SyncEngine.Change> changes = parse(body);
        ObjectNode response = F.objectNode();
        response.set("results", sync.push(Caller.from(jwt).userId(), changes));
        return response;
    }

    /** Sprawdza „kopertę” żądania; wartości pól łatek sprawdza silnik (wynik rejected/validation_failed). */
    static List<SyncEngine.Change> parse(JsonNode body) {
        JsonNode changes = body == null ? null : body.get("changes");
        if (changes == null || !changes.isArray() || changes.isEmpty()) {
            throw ApiException.badRequest("validation_failed", "Pole changes musi być niepustą tablicą");
        }
        if (changes.size() > MAX_CHANGES) {
            throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "payload_too_large",
                    "Maksymalnie " + MAX_CHANGES + " zmian w jednym żądaniu");
        }
        List<SyncEngine.Change> out = new ArrayList<>();
        for (int i = 0; i < changes.size(); i++) {
            JsonNode c = changes.get(i);
            try {
                JsonNode patch = c.get("patch");
                JsonNode base = c.get("baseVersion");
                if (!c.get("entity").isString() || patch == null || !patch.isObject()
                        || base == null || !base.isIntegralNumber() || base.longValue() < 0) {
                    throw new IllegalArgumentException();
                }
                out.add(new SyncEngine.Change(
                        UUID.fromString(c.get("opId").asString()),
                        c.get("entity").asString(),
                        UUID.fromString(c.get("id").asString()),
                        base.longValue(),
                        (ObjectNode) patch));
            } catch (RuntimeException e) {
                throw ApiException.badRequest("validation_failed",
                        "changes[" + i + "]: wymagane opId (UUID), entity, id (UUID), baseVersion (>= 0) i patch (obiekt)");
            }
        }
        return out;
    }
}
