package app.mindspen.server.notebook;

import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import app.mindspen.server.error.ApiException;
import app.mindspen.server.sync.EntityType;
import app.mindspen.server.sync.JdbcRecordStore;
import app.mindspen.server.sync.StoredRecord;
import app.mindspen.server.sync.SyncEngine;
import app.mindspen.server.user.UserAccounts;
import app.mindspen.server.user.UserRepository;

/** Udostępnianie notatników innym użytkownikom (api/README.md, rozdział 5). */
@Service
public class NotebookMembers {

    public record MemberDto(UUID userId, String displayName, String email, String role) {
    }

    public record AddMemberRequest(@NotBlank @Email @Size(max = 254) String email,
                                   @NotNull @Pattern(regexp = "editor|viewer") String role) {
    }

    /** Rola `owner` oznacza przekazanie notatnika. */
    public record UpdateMemberRequest(@NotNull @Pattern(regexp = "owner|editor|viewer") String role) {
    }

    private final JdbcRecordStore store;
    private final SyncEngine engine;
    private final UserRepository users;
    private final JdbcClient jdbc;

    public NotebookMembers(JdbcRecordStore store, SyncEngine engine, UserRepository users, JdbcClient jdbc) {
        this.store = store;
        this.engine = engine;
        this.users = users;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<MemberDto> list(UUID caller, UUID notebookId) {
        requireNotebook(notebookId);
        if (store.memberRole(notebookId, caller).isEmpty()) throw ApiException.forbidden();
        return jdbc.sql("""
                        select u.id, u.display_name, u.email, r.data ->> 'role' as role
                        from records r join users u on u.id = r.member_user_id
                        where r.entity = 'notebookMember' and r.scope_notebook_id = ? and not r.deleted
                        order by case r.data ->> 'role' when 'owner' then 0 when 'editor' then 1 else 2 end, u.display_name
                        """)
                .param(notebookId)
                .query((rs, n) -> new MemberDto(rs.getObject("id", UUID.class), rs.getString("display_name"),
                        rs.getString("email"), rs.getString("role")))
                .list();
    }

    @Transactional
    public MemberDto add(UUID caller, UUID notebookId, AddMemberRequest req) {
        StoredRecord notebook = requireNotebook(notebookId);
        requireOwner(caller, notebookId);
        if ("inbox".equals(notebook.string("kind"))) throw ApiException.forbidden();
        UserRepository.UserRow user = users.findByEmail(UserAccounts.normalizeEmail(req.email()))
                .orElseThrow(ApiException::notFound);
        if (store.memberRole(notebookId, user.id()).isPresent()) {
            throw ApiException.conflict("member_exists", "Ta osoba ma już dostęp do notatnika");
        }
        engine.putMember(caller, notebookId, user.id(), req.role());
        return new MemberDto(user.id(), user.displayName(), user.email(), req.role());
    }

    @Transactional
    public MemberDto changeRole(UUID caller, UUID notebookId, UUID userId, UpdateMemberRequest req) {
        requireNotebook(notebookId);
        requireOwner(caller, notebookId);
        String current = store.memberRole(notebookId, userId).orElseThrow(ApiException::notFound);
        if (current.equals("owner")) throw ApiException.forbidden();
        if (req.role().equals("owner")) engine.transferOwnership(caller, notebookId, userId);
        else engine.putMember(caller, notebookId, userId, req.role());
        UserRepository.UserRow user = users.findById(userId).orElseThrow();
        return new MemberDto(user.id(), user.displayName(), user.email(), req.role());
    }

    /** Właściciel usuwa członka albo członek sam opuszcza notatnik. Właściciel nie może odejść. */
    @Transactional
    public void remove(UUID caller, UUID notebookId, UUID userId) {
        requireNotebook(notebookId);
        String callerRole = store.memberRole(notebookId, caller).orElseThrow(ApiException::forbidden);
        String targetRole = store.memberRole(notebookId, userId).orElseThrow(ApiException::notFound);
        boolean leaving = caller.equals(userId);
        if (targetRole.equals("owner") || (!leaving && !callerRole.equals("owner"))) throw ApiException.forbidden();
        engine.removeMember(caller, notebookId, userId);
    }

    private StoredRecord requireNotebook(UUID notebookId) {
        return store.find(EntityType.NOTEBOOK, notebookId).filter(n -> !n.deleted).orElseThrow(ApiException::notFound);
    }

    private void requireOwner(UUID caller, UUID notebookId) {
        if (!store.memberRole(notebookId, caller).filter("owner"::equals).isPresent()) throw ApiException.forbidden();
    }
}
