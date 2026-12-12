package app.mindspen.server.sync;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Sprawdza wartości pól łatki zgodnie ze schematami *Patch z openapi.yaml.
 * Identyfikatory UUID są przy okazji normalizowane do małych liter.
 */
final class PatchValidator {

    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Set<String> BLOCK_TYPES = Set.of(
            "paragraph", "heading", "bullet", "numbered", "checkbox", "quote", "code", "divider", "image", "file");
    private static final Set<String> MARK_TYPES = Set.of(
            "bold", "italic", "underline", "strike", "code", "highlight", "link", "color", "font", "size");
    /** Formatowanie z wartością (`value`) i dozwolone wartości — api/README.md, rozdział 4. */
    private static final Map<String, Set<String>> MARK_VALUES = Map.of(
            "color", Set.of("red", "orange", "yellow", "green", "blue", "purple", "gray"),
            "font", Set.of("serif", "mono", "hand"),
            "size", Set.of("small", "large", "huge"));
    private static final Set<String> UUID_FIELDS = Set.of("notebookId", "noteId", "tagId");
    private static final Set<String> NULLABLE_UUID_FIELDS = Set.of("attachmentId", "conflictOf", "groupId");

    private PatchValidator() {
    }

    /** @return opis błędu albo null, jeśli łatka jest poprawna */
    static String validate(EntityType entity, ObjectNode patch) {
        for (Map.Entry<String, JsonNode> e : patch.properties()) {
            String error = validateField(entity, e.getKey(), e.getValue(), patch);
            if (error != null) return e.getKey() + ": " + error;
        }
        return null;
    }

    private static String validateField(EntityType entity, String f, JsonNode v, ObjectNode patch) {
        if (UUID_FIELDS.contains(f)) return uuid(v, false, patch, f);
        if (NULLABLE_UUID_FIELDS.contains(f)) return uuid(v, true, patch, f);
        return switch (f) {
            case "deleted", "pinned", "checked" -> v.isBoolean() ? null : "oczekiwano true/false";
            case "createdAt", "editedAt" -> dateTime(v, false);
            case "trashedAt" -> dateTime(v, true);
            case "title" -> string(v, true, 0, 200);
            case "name" -> string(v, false, 1, entity == EntityType.TAG ? 100 : 200);
            case "icon" -> string(v, true, 0, 16);
            case "text" -> string(v, false, 0, 100_000);
            case "language" -> string(v, true, 0, 32);
            case "mimeType", "fileName" -> string(v, false, 0, 255);
            case "position" -> v.isString() && v.asString().length() <= 128 && FractionalIndex.isValid(v.asString())
                    ? null : "niepoprawny indeks kolejności";
            case "type" -> v.isString() && BLOCK_TYPES.contains(v.asString()) ? null : "nieznany typ bloku";
            case "level" -> integer(v, true, 1, 3);
            case "indent" -> integer(v, false, 0, 6);
            case "size" -> integer(v, false, 0, Long.MAX_VALUE);
            case "width", "height" -> integer(v, true, 0, Integer.MAX_VALUE);
            case "sha256" -> v.isString() && SHA256.matcher(v.asString()).matches() ? null : "oczekiwano SHA-256 (hex)";
            case "thumbnailSha256" -> v.isNull() || (v.isString() && SHA256.matcher(v.asString()).matches())
                    ? null : "oczekiwano SHA-256 (hex) albo null";
            case "marks" -> marks(v);
            default -> "nieznane pole";
        };
    }

    private static String uuid(JsonNode v, boolean nullable, ObjectNode patch, String f) {
        if (v.isNull()) return nullable ? null : "pole nie może być null";
        if (!v.isString()) return "oczekiwano UUID";
        try {
            patch.put(f, UUID.fromString(v.asString()).toString());
            return null;
        } catch (IllegalArgumentException e) {
            return "oczekiwano UUID";
        }
    }

    private static String dateTime(JsonNode v, boolean nullable) {
        if (v.isNull()) return nullable ? null : "pole nie może być null";
        if (!v.isString()) return "oczekiwano daty ISO 8601";
        try {
            OffsetDateTime.parse(v.asString());
            return null;
        } catch (DateTimeParseException e) {
            return "oczekiwano daty ISO 8601";
        }
    }

    private static String string(JsonNode v, boolean nullable, int min, int max) {
        if (v.isNull()) return nullable ? null : "pole nie może być null";
        if (!v.isString()) return "oczekiwano tekstu";
        int len = v.asString().length();
        return len < min || len > max ? "długość poza zakresem " + min + "–" + max : null;
    }

    private static String integer(JsonNode v, boolean nullable, long min, long max) {
        if (v.isNull()) return nullable ? null : "pole nie może być null";
        if (!v.isIntegralNumber() || !v.canConvertToLong()) return "oczekiwano liczby całkowitej";
        long x = v.longValue();
        return x < min || x > max ? "wartość poza zakresem" : null;
    }

    private static String marks(JsonNode v) {
        if (!v.isArray()) return "oczekiwano tablicy";
        if (v.size() > 2000) return "za dużo elementów";
        for (JsonNode m : v) {
            if (!m.isObject()) return "oczekiwano obiektów";
            for (Map.Entry<String, JsonNode> e : m.properties()) {
                if (!Set.of("type", "start", "end", "href", "value").contains(e.getKey())) return "nieznane pole " + e.getKey();
            }
            JsonNode type = m.get("type");
            JsonNode start = m.get("start");
            JsonNode end = m.get("end");
            JsonNode href = m.get("href");
            if (type == null || !type.isString() || !MARK_TYPES.contains(type.asString())) return "nieznany typ formatowania";
            if (start == null || !start.isIntegralNumber() || start.longValue() < 0) return "niepoprawny start";
            if (end == null || !end.isIntegralNumber() || end.longValue() <= start.longValue()) return "niepoprawny end";
            if (href != null && !href.isNull() && (!href.isString() || href.asString().length() > 2048)) {
                return "niepoprawny href";
            }
            JsonNode value = m.get("value");
            Set<String> allowed = MARK_VALUES.get(type.asString());
            if (allowed != null && (value == null || !value.isString() || !allowed.contains(value.asString()))) {
                return "niepoprawna wartość formatowania";
            }
            if (allowed == null && value != null && !value.isNull()) return "formatowanie bez wartości";
        }
        return null;
    }
}
