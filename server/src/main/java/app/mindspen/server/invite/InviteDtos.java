package app.mindspen.server.invite;

import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

public final class InviteDtos {

    private InviteDtos() {
    }

    public record InviteDto(UUID id, String email, Instant createdAt, Instant expiresAt, Instant usedAt, UUID usedBy,
                            Instant mailedAt) {
    }

    /** `sendMail` — wyślij zaproszenie na `email`. */
    public record CreateInviteRequest(@Email @Size(max = 254) String email, @Min(1) @Max(30) Integer expiresInDays, Boolean sendMail) {
    }

    public record InviteCreated(InviteDto invite, String token, String url) {
    }

    /** `confirmEmail` — przy zakładaniu konta trzeba podać kod z wiadomości (POST /auth/register/code). */
    public record InviteCheck(boolean valid, String email, Instant expiresAt, boolean confirmEmail) {
    }
}
