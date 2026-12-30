package app.mindspen.server.system;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import app.mindspen.server.blob.BlobService;
import app.mindspen.server.sync.JdbcRecordStore;

/**
 * Nocne sprzątanie (api/README.md, rozdziały 6.2 i 7):
 * tombstones i wpisy utraty dostępu starsze niż 90 dni, wyniki operacji push starsze niż 30 dni,
 * pliki bez żadnego żywego załącznika starsze niż 7 dni.
 */
@Component
public class Maintenance {

    static final Duration TOMBSTONE_RETENTION = Duration.ofDays(90);
    static final Duration PROCESSED_OPS_RETENTION = Duration.ofDays(30);
    static final Duration ORPHAN_BLOB_GRACE = Duration.ofDays(7);

    private static final Logger log = LoggerFactory.getLogger(Maintenance.class);

    public record Report(int records, int revocations, int processedOps, int blobs) {
    }

    private final JdbcClient jdbc;
    private final JdbcRecordStore store;
    private final BlobService blobs;
    private final TransactionTemplate tx;
    private final Clock clock;

    public Maintenance(JdbcClient jdbc, JdbcRecordStore store, BlobService blobs, TransactionTemplate tx, Clock clock) {
        this.jdbc = jdbc;
        this.store = store;
        this.blobs = blobs;
        this.tx = tx;
        this.clock = clock;
    }

    @Scheduled(cron = "${mindspen.maintenance-cron:0 30 3 * * *}")
    void nightly() {
        Report r = run(clock.instant());
        log.info("Sprzątanie: rekordy {}, revocations {}, operacje {}, pliki {}", r.records(), r.revocations(),
                r.processedOps(), r.blobs());
    }

    public Report run(Instant now) {
        int[] counts = tx.execute(s -> {
            store.lockForWrite(); // nie usuwamy niczego w trakcie zapisu synchronizacji
            var tombstoneLimit = now.minus(TOMBSTONE_RETENTION).atOffset(ZoneOffset.UTC);
            List<Long> records = jdbc.sql("delete from records where deleted and updated_at < ? returning seq")
                    .param(tombstoneLimit).query(Long.class).list();
            List<Long> revocations = jdbc.sql("delete from revocations where created_at < ? returning seq")
                    .param(tombstoneLimit).query(Long.class).list();
            long purged = java.util.stream.Stream.concat(records.stream(), revocations.stream())
                    .mapToLong(Long::longValue).max().orElse(0);
            jdbc.sql("update sync_state set purged_seq = greatest(purged_seq, ?) where id = 1").param(purged).update();
            int ops = jdbc.sql("delete from processed_ops where created_at < ?")
                    .param(now.minus(PROCESSED_OPS_RETENTION).atOffset(ZoneOffset.UTC)).update();
            jdbc.sql("delete from email_codes where expires_at < ?").param(now.atOffset(ZoneOffset.UTC)).update();
            jdbc.sql("delete from password_resets where expires_at < ?").param(now.atOffset(ZoneOffset.UTC)).update();
            return new int[]{records.size(), revocations.size(), ops};
        });

        List<String> orphans = jdbc.sql("""
                        select b.sha256 from blobs b
                        where b.created_at < ? and not exists (
                            select 1 from records r
                            where r.entity = 'attachment' and not r.deleted
                              and (r.data ->> 'sha256' = b.sha256 or r.data ->> 'thumbnailSha256' = b.sha256))
                        """)
                .param(now.minus(ORPHAN_BLOB_GRACE).atOffset(ZoneOffset.UTC))
                .query(String.class)
                .list();
        for (String sha : orphans) {
            jdbc.sql("delete from blobs where sha256 = ?").param(sha).update();
            blobs.deleteFile(sha);
        }
        return new Report(counts[0], counts[1], counts[2], orphans.size());
    }
}
