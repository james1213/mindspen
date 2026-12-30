package app.mindspen.server.note;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import app.mindspen.server.notebook.NotebookMembers.AddMemberRequest;
import app.mindspen.server.notebook.NotebookMembers.MemberDto;
import app.mindspen.server.security.Caller;

@RestController
@RequestMapping("/api/v1/notes/{noteId}/members")
public class NoteMembersController {

    /** Notatki nie da się przekazać (rola `owner`) — należy do właściciela notatnika. */
    public record UpdateRoleRequest(@NotNull @Pattern(regexp = "editor|viewer") String role) {
    }

    private final NoteMembers members;

    public NoteMembersController(NoteMembers members) {
        this.members = members;
    }

    @GetMapping
    List<MemberDto> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID noteId) {
        return members.list(Caller.from(jwt).userId(), noteId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    MemberDto add(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID noteId, @Valid @RequestBody AddMemberRequest req) {
        return members.add(Caller.from(jwt).userId(), noteId, req);
    }

    @PatchMapping("/{userId}")
    MemberDto update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID noteId, @PathVariable UUID userId,
                     @Valid @RequestBody UpdateRoleRequest req) {
        return members.changeRole(Caller.from(jwt).userId(), noteId, userId, req.role());
    }

    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID noteId, @PathVariable UUID userId) {
        members.remove(Caller.from(jwt).userId(), noteId, userId);
    }
}
