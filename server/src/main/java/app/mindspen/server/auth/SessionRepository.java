package app.mindspen.server.auth;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Sesje urządzeń (jedna na logowanie) z jednorazowymi refresh tokenami. */
@Repository
public class SessionRepository {

    public record SessionRow(UUID id, UUID userId, String client, String deviceName, Instant createdAt,
                             Instant lastUsedAt, Instant expiresAt, Instant revokedAt) {

        public boolean isActive(Instant now) {
            return revokedAt == null && expiresAt.isAfter(now);
        }
    }

    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;

    public SessionRepository(JdbcClient jdbc, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.events = events;
    }

    public void create(SessionRow s, byte[] refreshHash) {
        jdbc.sql("""
                        insert into sessions (id, user_id, client, device_name, refresh_hash, created_at, last_used_at, expires_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(s.id(), s.userId(), s.client(), s.deviceName(), refreshHash, ts(s.createdAt()),
                        ts(s.lastUsedAt()), ts(s.expiresAt()))
                .update();
    }

    public Optional<SessionRow> findByRefreshHash(byte[] hash) {
        return jdbc.sql("select * from sessions where refresh_hash = ?").param(hash).query(this::map).optional();
    }

    public Optional<SessionRow> findByPreviousRefreshHash(byte[] hash) {
        return jdbc.sql("select * from sessions where previous_refresh_hash = ?").param(hash).query(this::map).optional();
    }

    public void rotate(UUID id, byte[] newHash, byte[] oldHash, Instant now, Instant expiresAt) {
        jdbc.sql("""
                        update sessions set refresh_hash = ?, previous_refresh_hash = ?, last_used_at = ?, expires_at = ?
                        where id = ?
                        """)
                .params(newHash, oldHash, ts(now), ts(expiresAt), id)
                .update();
    }

    public boolean isActive(UUID id, Instant now) {
        return jdbc.sql("select count(*) from sessions where id = ? and revoked_at is null and expires_at > ?")
                .params(id, ts(now))
                .query(Long.class)
                .single() > 0;
    }

    public List<SessionRow> listActive(UUID userId, Instant now) {
        return jdbc.sql("""
                        select * from sessions where user_id = ? and revoked_at is null and expires_at > ?
                        order by last_used_at desc
                        """)
                .params(userId, ts(now))
                .query(this::map)
                .list();
    }

    public boolean revoke(UUID id, UUID userId, Instant now) {
        events.publishEvent(new SessionsRevokedEvent());
        return jdbc.sql("update sessions set revoked_at = ? where id = ? and user_id = ? and revoked_at is null")
                .params(ts(now), id, userId)
                .update() > 0;
    }

    public void revokeAll(UUID userId, Instant now) {
        events.publishEvent(new SessionsRevokedEvent());
        jdbc.sql("update sessions set revoked_at = ? where user_id = ? and revoked_at is null").params(ts(now), userId).update();
    }

    public void revokeAllExcept(UUID userId, UUID keep, Instant now) {
        events.publishEvent(new SessionsRevokedEvent());
        jdbc.sql("update sessions set revoked_at = ? where user_id = ? and id <> ? and revoked_at is null")
                .params(ts(now), userId, keep)
                .update();
    }

    private SessionRow map(ResultSet rs, int n) throws SQLException {
        return new SessionRow(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                rs.getString("client"), rs.getString("device_name"), instant(rs, "created_at"),
                instant(rs, "last_used_at"), instant(rs, "expires_at"), instant(rs, "revoked_at"));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static OffsetDateTime ts(Instant i) {
        return i == null ? null : i.atOffset(ZoneOffset.UTC);
    }
}
