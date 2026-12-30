package app.mindspen.server.sync;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import app.mindspen.server.support.Fixtures;

import static org.assertj.core.api.Assertions.assertThat;

class DerivedIdsTest {

    private final JsonNode fx = Fixtures.read("derived-ids.json");

    private static UUID uuid(JsonNode n) {
        return UUID.fromString(n.asString());
    }

    @Test
    void matchesFixtures() {
        for (JsonNode c : fx.get("nameUuid")) {
            assertThat(DerivedIds.nameUuid(c.get("name").asString()).toString()).isEqualTo(c.get("expected").asString());
        }
        for (JsonNode c : fx.get("conflictCopy")) {
            assertThat(DerivedIds.conflictCopy(uuid(c.get("opId")))).isEqualTo(uuid(c.get("expected")));
        }
        for (JsonNode c : fx.get("noteTag")) {
            assertThat(DerivedIds.noteTag(uuid(c.get("noteId")), uuid(c.get("tagId")))).isEqualTo(uuid(c.get("expected")));
        }
        for (JsonNode c : fx.get("notebookMember")) {
            assertThat(DerivedIds.notebookMember(uuid(c.get("notebookId")), uuid(c.get("userId"))))
                    .isEqualTo(uuid(c.get("expected")));
        }
        for (JsonNode c : fx.get("noteMember")) {
            assertThat(DerivedIds.noteMember(uuid(c.get("noteId")), uuid(c.get("userId")))).isEqualTo(uuid(c.get("expected")));
        }
    }
}
