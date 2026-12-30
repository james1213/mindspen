package app.mindspen.server.auth;

import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import app.mindspen.server.user.UserDto;

/** Struktury danych endpointów /auth — zgodne ze schematami w openapi.yaml. */
public final class AuthDtos {

    private AuthDtos() {
    }

    public static final String CLIENTS = "web|android|desktop";

    public record LoginRequest(
            @NotBlank @Email @Size(max = 254) String email,
            @NotNull @Size(max = 200) String password,
            @NotNull @Pattern(regexp = CLIENTS) String client,
            @NotBlank @Size(max = 100) String deviceName) {
    }

    public record RegisterRequest(
            @NotNull @Size(min = 16, max = 128) String inviteToken,
            @NotBlank @Email @Size(max = 254) String email,
            @NotNull @Size(min = 10, max = 200) String password,
            @NotBlank @Size(max = 100) String displayName,
            @NotNull @Pattern(regexp = CLIENTS) String client,
            @NotBlank @Size(max = 100) String deviceName,
            @Pattern(regexp = "\\d{6}") String emailCode) {
    }

    /** Prośba o kod potwierdzający adres przy zakładaniu konta. */
    public record EmailCodeRequest(@NotNull @Size(min = 16, max = 128) String inviteToken,
                                   @NotBlank @Email @Size(max = 254) String email) {
    }

    /** „Nie pamiętam hasła”. */
    public record ResetMailRequest(@NotBlank @Email @Size(max = 254) String email) {
    }

    /** Token z linku do zmiany hasła (część adresu po „#”). */
    public record ResetCheckRequest(@NotNull @Size(min = 16, max = 128) String token) {
    }

    public record ResetPasswordRequest(@NotNull @Size(min = 16, max = 128) String token,
                                       @NotNull @Size(min = 10, max = 200) String newPassword) {
    }

    public record RefreshRequest(String refreshToken) {
    }

    public record TokenResponse(
            String accessToken,
            Instant accessTokenExpiresAt,
            String refreshToken,
            Instant refreshTokenExpiresAt,
            UUID sessionId,
            UserDto user) {
    }

    public record SessionDto(UUID id, String client, String deviceName, Instant createdAt, Instant lastUsedAt,
                             boolean current) {
    }
}
