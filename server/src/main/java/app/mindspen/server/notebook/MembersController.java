package app.mindspen.server.notebook;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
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
import app.mindspen.server.security.Caller;

@RestController
@RequestMapping("/api/v1/notebooks/{notebookId}/members")
public class MembersController {

    private final NotebookMembers members;

    public MembersController(NotebookMembers members) {
        this.members = members;
    }

    @GetMapping
    List<NotebookMembers.MemberDto> list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID notebookId) {
        return members.list(Caller.from(jwt).userId(), notebookId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    NotebookMembers.MemberDto add(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID notebookId,
                                  @Valid @RequestBody NotebookMembers.AddMemberRequest req) {
        return members.add(Caller.from(jwt).userId(), notebookId, req);
    }

    @PatchMapping("/{userId}")
    NotebookMembers.MemberDto update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID notebookId,
                                     @PathVariable UUID userId, @Valid @RequestBody NotebookMembers.UpdateMemberRequest req) {
        return members.changeRole(Caller.from(jwt).userId(), notebookId, userId, req);
    }

    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID notebookId, @PathVariable UUID userId) {
        members.remove(Caller.from(jwt).userId(), notebookId, userId);
    }
}
