package app.mindspen.server.note;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import app.mindspen.server.error.ApiException;
import app.mindspen.server.notebook.NotebookMembers.AddMemberRequest;
import app.mindspen.server.notebook.NotebookMembers.MemberDto;
import app.mindspen.server.sync.EntityType;
import app.mindspen.server.sync.JdbcRecordStore;
import app.mindspen.server.sync.StoredRecord;
import app.mindspen.server.sync.SyncEngine;
import app.mindspen.server.user.UserAccounts;
import app.mindspen.server.user.UserRepository;

/**
 * Udostępnianie pojedynczych notatek (api/README.md, rozdział 5). Zarządza nimi właściciel notatnika, w którym
 * notatka leży — także Skrzynki, której samej udostępnić się nie da.
 */
@Service
public class NoteMembers {

    private final JdbcRecordStore store;
    private final SyncEngine engine;
    private final UserRepository users;
    private final JdbcClient jdbc;

    public NoteMembers(JdbcRecordStore store, SyncEngine engine, UserRepository users, JdbcClient jdbc) {
        this.store = store;
        this.engine = engine;
        this.users = users;
        this.jdbc = jdbc;
    }

    /** Właściciel i osoby z dostępem do tej notatki (bez pozostałych członków notatnika). */
    @Transactional(readOnly = true)
    public List<MemberDto> list(UUID caller, UUID noteId) {
        UUID notebookId = requireNote(noteId).uuid("notebookId");
        if (store.memberRole(notebookId, caller).isEmpty() && store.noteRole(noteId, caller).isEmpty()) throw ApiException.forbidden();
        return jdbc.sql("""
                        select u.id, u.display_name, u.email, r.data ->> 'role' as role
                        from records r join users u on u.id = r.member_user_id
                        where not r.deleted and ((r.entity = 'noteMember' and r.note_id = ?)
                            or (r.entity = 'notebookMember' and r.scope_notebook_id = ? and r.data ->> 'role' = 'owner'))
                        order by case r.data ->> 'role' when 'owner' then 0 when 'editor' then 1 else 2 end, u.display_name
                        """)
                .params(noteId, notebookId)
                .query((rs, n) -> new MemberDto(rs.getObject("id", UUID.class), rs.getString("display_name"),
                        rs.getString("email"), rs.getString("role")))
                .list();
    }

    @Transactional
    public MemberDto add(UUID caller, UUID noteId, AddMemberRequest req) {
        UUID notebookId = requireOwner(caller, noteId);
        UserRepository.UserRow user = users.findByEmail(UserAccounts.normalizeEmail(req.email()))
                .orElseThrow(ApiException::notFound);
        if (store.memberRole(notebookId, user.id()).isPresent() || store.noteRole(noteId, user.id()).isPresent()) {
            throw ApiException.conflict("member_exists", "Ta osoba ma już dostęp do notatki");
        }
        engine.putNoteMember(caller, noteId, user.id(), req.role());
        return new MemberDto(user.id(), user.displayName(), user.email(), req.role());
    }

    @Transactional
    public MemberDto changeRole(UUID caller, UUID noteId, UUID userId, String role) {
        requireOwner(caller, noteId);
        if (store.noteRole(noteId, userId).isEmpty()) throw ApiException.notFound();
        engine.putNoteMember(caller, noteId, userId, role);
        UserRepository.UserRow user = users.findById(userId).orElseThrow();
        return new MemberDto(user.id(), user.displayName(), user.email(), role);
    }

    /** Właściciel odbiera dostęp albo osoba sama rezygnuje z udostępnionej notatki. */
    @Transactional
    public void remove(UUID caller, UUID noteId, UUID userId) {
        if (!caller.equals(userId)) requireOwner(caller, noteId);
        else requireNote(noteId);
        if (store.noteRole(noteId, userId).isEmpty()) throw ApiException.notFound();
        engine.removeNoteMember(caller, noteId, userId);
    }

    private StoredRecord requireNote(UUID noteId) {
        return store.find(EntityType.NOTE, noteId).filter(n -> !n.deleted).orElseThrow(ApiException::notFound);
    }

    private UUID requireOwner(UUID caller, UUID noteId) {
        UUID notebookId = requireNote(noteId).uuid("notebookId");
        if (!store.memberRole(notebookId, caller).filter("owner"::equals).isPresent()) throw ApiException.forbidden();
        return notebookId;
    }
}
