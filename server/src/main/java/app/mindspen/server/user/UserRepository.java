package app.mindspen.server.user;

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
import app.mindspen.server.error.ApiException;

@Repository
public class UserRepository {

    public record UserRow(UUID id, String email, String displayName, String passwordHash, String role,
                          UUID inboxNotebookId, Instant createdAt) {

        public UserDto toDto() {
            return new UserDto(id, email, displayName, role, inboxNotebookId, createdAt);
        }
    }

    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UserRow u) {
        jdbc.sql("""
                        insert into users (id, email, display_name, password_hash, role, inbox_notebook_id, created_at)
                        values (?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(u.id(), u.email(), u.displayName(), u.passwordHash(), u.role(), u.inboxNotebookId(),
                        u.createdAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    public Optional<UserRow> findById(UUID id) {
        return jdbc.sql("select * from users where id = ?").param(id).query(this::map).optional();
    }

    public Optional<UserRow> findByEmail(String email) {
        return jdbc.sql("select * from users where email = ?").param(email).query(this::map).optional();
    }

    /** Wszystkie konta, alfabetycznie po adresie. */
    public List<UserRow> list() {
        return jdbc.sql("select * from users order by email").query(this::map).list();
    }

    public void requireAdmin(UUID id) {
        if (!findById(id).map(u -> u.role().equals("admin")).orElse(false)) throw ApiException.forbidden();
    }

    public long count() {
        return jdbc.sql("select count(*) from users").query(Long.class).single();
    }

    public void updateDisplayName(UUID id, String displayName) {
        jdbc.sql("update users set display_name = ? where id = ?").params(displayName, id).update();
    }

    /** Nowe hasło unieważnia też czekający link do jego zmiany. */
    public void updatePasswordHash(UUID id, String hash) {
        jdbc.sql("update users set password_hash = ? where id = ?").params(hash, id).update();
        jdbc.sql("delete from password_resets where user_id = ?").param(id).update();
    }

    private UserRow map(ResultSet rs, int n) throws SQLException {
        return new UserRow(rs.getObject("id", UUID.class), rs.getString("email"), rs.getString("display_name"),
                rs.getString("password_hash"), rs.getString("role"), rs.getObject("inbox_notebook_id", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
