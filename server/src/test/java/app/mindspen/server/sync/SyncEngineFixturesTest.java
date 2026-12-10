package app.mindspen.server.sync;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import app.mindspen.server.support.Fixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static app.mindspen.server.sync.Json.F;

/** Reguły synchronizacji na scenariuszach z api/fixtures/sync — magazyn w pamięci. */
class SyncEngineFixturesTest {

    static Stream<String> scenarios() {
        return Fixtures.syncScenarios();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scenarios")
    void scenario(String file) {
        JsonNode fx = Fixtures.read("sync/" + file);
        JsonNode given = fx.get("given");

        InMemoryRecordStore store = new InMemoryRecordStore();
        given.get("users").forEach(u -> store.addUser(UUID.fromString(u.get("id").asString()), u.get("displayName").asString()));
        Clock clock = Clock.fixed(StoredRecord.parseInstant(given.get("now").asString()), ZoneOffset.UTC);
        SyncEngine engine = new SyncEngine(store, clock);
        Fixtures.givenRecords(fx).forEach(engine::importRecord);
        store.seq = given.get("seq").longValue();

        ArrayNode responses = F.arrayNode();
        for (JsonNode request : fx.get("when")) {
            ObjectNode response = F.objectNode();
            response.set("results", engine.push(UUID.fromString(request.get("userId").asString()), Fixtures.changes(request)));
            responses.add(response);
        }

        Fixtures.assertSame("Odpowiedzi", fx.get("then").get("responses"), responses);
        assertThat(store.seq).as("seq").isEqualTo(fx.get("then").get("seq").longValue());
        Fixtures.assertRecords(fx.get("then").get("records"), store.all());

        ArrayNode revocations = F.arrayNode();
        store.revocations.stream().sorted(Comparator.comparingLong(InMemoryRecordStore.Revocation::seq)).forEach(r -> {
            ObjectNode n = revocations.addObject();
            n.put("seq", r.seq());
            n.put("userId", r.userId().toString());
            n.put("entity", r.entity().json);
            n.put("id", r.recordId().toString());
        });
        Fixtures.assertSame("Revocations", fx.get("then").get("revocations"), revocations);
    }
}
