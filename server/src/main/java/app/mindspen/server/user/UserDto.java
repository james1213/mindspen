package app.mindspen.server.user;

import java.time.Instant;
import java.util.UUID;

/** Schemat `User` z openapi.yaml. */
public record UserDto(UUID id, String email, String displayName, String role, UUID inboxNotebookId, Instant createdAt) {
}
