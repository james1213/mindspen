package app.mindspen.server.invite;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class InviteRepository {

    public record InviteRow(UUID id, String email, UUID createdBy, Instant createdAt, Instant expiresAt,
                            Instant usedAt, UUID usedBy) {

        public boolean isUsable(Instant now) {
            return usedAt == null && expiresAt.isAfter(now);
        }

        public InviteDtos.InviteDto toDto() {
            return new InviteDtos.InviteDto(id, email, createdAt, expiresAt, usedAt, usedBy);
        }
    }

    private final JdbcClient jdbc;

    public InviteRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(InviteRow i, byte[] tokenHash) {
        jdbc.sql("""
                        insert into invites (id, token_hash, email, created_by, created_at, expires_at)
                        values (?, ?, ?, ?, ?, ?)
                        """)
                .params(i.id(), tokenHash, i.email(), i.createdBy(), ts(i.createdAt()), ts(i.expiresAt()))
                .update();
    }

    public Optional<InviteRow> findByTokenHash(byte[] hash) {
        return jdbc.sql("select * from invites where token_hash = ?").param(hash).query(this::map).optional();
    }

    /** Blokuje wiersz do końca transakcji — dwie rejestracje nie wykorzystają jednego zaproszenia. */
    public Optional<InviteRow> lockByTokenHash(byte[] hash) {
        return jdbc.sql("select * from invites where token_hash = ? for update").param(hash).query(this::map).optional();
    }

    public List<InviteRow> list() {
        return jdbc.sql("select * from invites order by created_at desc").query(this::map).list();
    }

    public boolean delete(UUID id) {
        return jdbc.sql("delete from invites where id = ?").param(id).update() > 0;
    }

    public void markUsed(UUID id, UUID userId, Instant now) {
        jdbc.sql("update invites set used_at = ?, used_by = ? where id = ?").params(ts(now), userId, id).update();
    }

    private InviteRow map(ResultSet rs, int n) throws SQLException {
        return new InviteRow(rs.getObject("id", UUID.class), rs.getString("email"),
                rs.getObject("created_by", UUID.class), instant(rs, "created_at"), instant(rs, "expires_at"),
                instant(rs, "used_at"), rs.getObject("used_by", UUID.class));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static OffsetDateTime ts(Instant i) {
        return i == null ? null : i.atOffset(ZoneOffset.UTC);
    }
}
