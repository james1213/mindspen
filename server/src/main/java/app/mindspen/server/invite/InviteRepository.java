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
import app.mindspen.server.auth.Tokens;
import app.mindspen.server.error.ApiException;

@Repository
public class InviteRepository {

    /** `openedFromMail` — zaproszenie znalezione po tokenie z wysłanej wiadomości, a nie z linku skopiowanego przez administratora. */
    public record InviteRow(UUID id, String email, UUID createdBy, Instant createdAt, Instant expiresAt,
                            Instant usedAt, UUID usedBy, Instant mailedAt, boolean openedFromMail) {

        public boolean isUsable(Instant now) {
            return usedAt == null && expiresAt.isAfter(now);
        }

        public InviteDtos.InviteDto toDto() {
            return new InviteDtos.InviteDto(id, email, createdAt, expiresAt, usedAt, usedBy, mailedAt);
        }
    }

    private final JdbcClient jdbc;

    public InviteRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** `mailTokenHash` — token do wysłania mailem; null, gdy zaproszenie nie idzie mailem. */
    public void insert(InviteRow i, byte[] tokenHash, byte[] mailTokenHash) {
        jdbc.sql("""
                        insert into invites (id, token_hash, mail_token_hash, email, created_by, created_at, expires_at)
                        values (?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(i.id(), tokenHash, mailTokenHash, i.email(), i.createdBy(), ts(i.createdAt()), ts(i.expiresAt()))
                .update();
    }

    public Optional<InviteRow> findByTokenHash(byte[] hash) {
        return byToken(hash, "");
    }

    private Optional<InviteRow> byToken(byte[] hash, String suffix) {
        return jdbc.sql("select *, mail_token_hash is not distinct from ? as from_mail from invites where token_hash = ? or mail_token_hash = ?" + suffix)
                .params(hash, hash, hash).query((rs, n) -> map(rs, rs.getBoolean("from_mail"))).optional();
    }

    /** Ważne zaproszenie dla tego adresu albo `invite_invalid`. */
    public InviteRow requireUsable(String token, String email, Instant now) {
        return requireUsable(findByTokenHash(Tokens.hash(token)), email, now);
    }

    /** Jak wyżej, z blokadą do końca transakcji — dwie rejestracje nie wykorzystają jednego zaproszenia. */
    public InviteRow lockUsable(String token, String email, Instant now) {
        return requireUsable(byToken(Tokens.hash(token), " for update"), email, now);
    }

    private static InviteRow requireUsable(Optional<InviteRow> found, String email, Instant now) {
        InviteRow invite = found.filter(i -> i.isUsable(now))
                .orElseThrow(() -> ApiException.badRequest("invite_invalid", "Zaproszenie jest nieważne lub wykorzystane"));
        if (invite.email() != null && !invite.email().equals(email)) {
            throw ApiException.badRequest("invite_invalid", "Zaproszenie jest na inny adres e-mail");
        }
        return invite;
    }

    public List<InviteRow> list() {
        return jdbc.sql("select * from invites order by created_at desc").query((rs, n) -> map(rs, false)).list();
    }

    public boolean delete(UUID id) {
        return jdbc.sql("delete from invites where id = ?").param(id).update() > 0;
    }

    public void markMailed(UUID id, Instant now) {
        jdbc.sql("update invites set mailed_at = ? where id = ?").params(ts(now), id).update();
    }

    public void markUsed(UUID id, UUID userId, Instant now) {
        jdbc.sql("update invites set used_at = ?, used_by = ? where id = ?").params(ts(now), userId, id).update();
    }

    private static InviteRow map(ResultSet rs, boolean openedFromMail) throws SQLException {
        return new InviteRow(rs.getObject("id", UUID.class), rs.getString("email"),
                rs.getObject("created_by", UUID.class), instant(rs, "created_at"), instant(rs, "expires_at"),
                instant(rs, "used_at"), rs.getObject("used_by", UUID.class), instant(rs, "mailed_at"), openedFromMail);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static OffsetDateTime ts(Instant i) {
        return i == null ? null : i.atOffset(ZoneOffset.UTC);
    }
}
