package app.mindspen.server.sync;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import app.mindspen.server.support.Fixtures;
import app.mindspen.server.support.TestDatabase;

import static org.assertj.core.api.Assertions.assertThat;
import static app.mindspen.server.sync.Json.F;

/** Te same scenariusze co {@link SyncEngineFixturesTest}, ale na PostgreSQL i {@link JdbcRecordStore}. */
class JdbcSyncEngineFixturesTest {

    private static JdbcClient jdbc;
    private static TransactionTemplate tx;

    @BeforeAll
    static void database() {
        DataSource ds = TestDatabase.dataSource(TestDatabase.newDatabaseUrl());
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    }

    static Stream<String> scenarios() {
        return Fixtures.syncScenarios();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scenarios")
    void scenario(String file) {
        JsonNode fx = Fixtures.read("sync/" + file);
        JsonNode given = fx.get("given");
        jdbc.sql("truncate records, revocations, processed_ops, sessions, invites, password_resets, email_codes, users").update();
        for (JsonNode u : given.get("users")) {
            jdbc.sql("""
                            insert into users (id, email, display_name, password_hash, role, inbox_notebook_id, created_at)
                            values (?, ?, ?, 'x', 'member', ?, now())
                            """)
                    .params(UUID.fromString(u.get("id").asString()), u.get("id").asString() + "@test",
                            u.get("displayName").asString(), UUID.randomUUID())
                    .update();
        }

        JdbcRecordStore store = new JdbcRecordStore(jdbc, Fixtures.JSON, event -> { });
        Clock clock = Clock.fixed(StoredRecord.parseInstant(given.get("now").asString()), ZoneOffset.UTC);
        SyncEngine engine = new SyncEngine(store, clock);
        tx.executeWithoutResult(s -> Fixtures.givenRecords(fx).forEach(engine::importRecord));
        jdbc.sql("select setval('sync_seq', ?)").param(given.get("seq").longValue()).query().singleRow();

        ArrayNode responses = F.arrayNode();
        for (JsonNode request : fx.get("when")) {
            ObjectNode response = F.objectNode();
            response.set("results", tx.execute(s ->
                    engine.push(UUID.fromString(request.get("userId").asString()), Fixtures.changes(request))));
            responses.add(response);
        }

        Fixtures.assertSame("Odpowiedzi", fx.get("then").get("responses"), responses);
        long seq = jdbc.sql("select last_value from sync_seq").query(Long.class).single();
        assertThat(seq).as("seq").isEqualTo(fx.get("then").get("seq").longValue());
        Fixtures.assertRecords(fx.get("then").get("records"),
                jdbc.sql("select * from records").query(store::map).list());

        ArrayNode revocations = F.arrayNode();
        jdbc.sql("select * from revocations order by seq").query((rs, n) -> {
            ObjectNode r = revocations.addObject();
            r.put("seq", rs.getLong("seq"));
            r.put("userId", rs.getString("user_id"));
            r.put("entity", rs.getString("entity"));
            r.put("id", rs.getString("record_id"));
            return r;
        }).list();
        Fixtures.assertSame("Revocations", fx.get("then").get("revocations"), revocations);
    }
}
