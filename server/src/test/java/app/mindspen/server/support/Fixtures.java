package app.mindspen.server.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import app.mindspen.server.sync.Json;
import app.mindspen.server.sync.StoredRecord;
import app.mindspen.server.sync.SyncEngine;

import static org.assertj.core.api.Assertions.fail;

/** Dostęp do wspólnych przypadków testowych z api/fixtures. */
public final class Fixtures {

    public static final JsonMapper JSON = JsonMapper.builder().build();

    private Fixtures() {
    }

    public static Path dir() {
        String d = System.getProperty("fixtures.dir");
        if (d == null) throw new IllegalStateException("Brak -Dfixtures.dir (ustawiane przez build.gradle.kts)");
        return Path.of(d);
    }

    public static JsonNode read(String relative) {
        try {
            return JSON.readTree(Files.readString(dir().resolve(relative)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Stream<String> syncScenarios() {
        try (Stream<Path> files = Files.list(dir().resolve("sync"))) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".json")).sorted().toList().stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Rekordy z `given` w kolejności, w której rodzice są przed dziećmi. */
    public static List<StoredRecord> givenRecords(JsonNode scenario) {
        List<String> order = List.of("notebook", "notebookMember", "note", "noteMember", "tag", "block", "attachment", "noteTag");
        List<JsonNode> nodes = new ArrayList<>();
        scenario.get("given").get("records").forEach(nodes::add);
        nodes.sort(Comparator.comparingInt(n -> order.indexOf(n.get("entity").asString())));
        return nodes.stream().map(StoredRecord::fromJson).toList();
    }

    public static List<SyncEngine.Change> changes(JsonNode request) {
        List<SyncEngine.Change> out = new ArrayList<>();
        for (JsonNode c : request.get("changes")) {
            out.add(new SyncEngine.Change(UUID.fromString(c.get("opId").asString()), c.get("entity").asString(),
                    UUID.fromString(c.get("id").asString()), c.get("baseVersion").longValue(), (ObjectNode) c.get("patch")));
        }
        return out;
    }

    public static void assertSame(String what, JsonNode expected, JsonNode actual) {
        if (!Json.same(expected, actual)) {
            fail(what + " różni się od oczekiwanego.%nOczekiwano:%n%s%nOtrzymano:%n%s",
                    JSON.writerWithDefaultPrettyPrinter().writeValueAsString(expected),
                    JSON.writerWithDefaultPrettyPrinter().writeValueAsString(actual));
        }
    }

    /** Porównuje stan wszystkich rekordów niezależnie od kolejności. */
    public static void assertRecords(JsonNode expected, List<StoredRecord> actual) {
        Map<String, JsonNode> exp = new HashMap<>();
        expected.forEach(r -> exp.put(r.get("entity").asString() + ":" + r.get("id").asString(), r));
        Map<String, JsonNode> act = new HashMap<>();
        actual.forEach(r -> act.put(r.entity.json + ":" + r.id, r.toJson()));
        if (!exp.keySet().equals(act.keySet())) {
            fail("Inny zbiór rekordów.%nOczekiwano: %s%nOtrzymano: %s", exp.keySet(), act.keySet());
        }
        exp.forEach((k, v) -> assertSame("Rekord " + k, v, act.get(k)));
    }

    public static ArrayNode array() {
        return Json.F.arrayNode();
    }
}
