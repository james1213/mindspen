package app.mindspen.server.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import app.mindspen.server.support.Fixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FractionalIndexTest {

    private final JsonNode fx = Fixtures.read("fractional-index.json");

    private static String str(JsonNode n) {
        return n == null || n.isNull() ? null : n.asString();
    }

    @Test
    void between() {
        for (JsonNode c : fx.get("between")) {
            assertThat(FractionalIndex.keyBetween(str(c.get("a")), str(c.get("b"))))
                    .as("keyBetween(%s, %s)", str(c.get("a")), str(c.get("b")))
                    .isEqualTo(c.get("expected").asString());
        }
    }

    @Test
    void invalid() {
        for (JsonNode c : fx.get("invalid")) {
            assertThatThrownBy(() -> FractionalIndex.keyBetween(str(c.get("a")), str(c.get("b"))))
                    .as("%s", c.get("why").asString())
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void sequences() {
        Map<String, java.util.function.UnaryOperator<String>> steps = Map.of(
                "append", p -> FractionalIndex.keyBetween(p, null),
                "prepend", p -> FractionalIndex.keyBetween(null, p),
                "insertAfterFirst", p -> FractionalIndex.keyBetween("a0", p == null ? "a1" : p));
        steps.forEach((name, step) -> {
            List<String> expected = new ArrayList<>();
            fx.get("sequences").get(name).get("keys").forEach(k -> expected.add(k.asString()));
            List<String> actual = new ArrayList<>();
            String last = null;
            for (int i = 0; i < expected.size(); i++) actual.add(last = step.apply(last));
            assertThat(actual).as(name).isEqualTo(expected);
        });
    }
}
