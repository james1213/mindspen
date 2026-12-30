package app.mindspen.server.user;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import app.mindspen.server.error.ApiException;
import app.mindspen.server.sync.JdbcRecordStore;
import app.mindspen.server.sync.SyncEngine;
import app.mindspen.server.util.UuidV7;

/** Zakładanie kont i zmiany profilu. */
@Service
public class UserAccounts {

    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final SyncEngine engine;
    private final JdbcRecordStore store;
    private final Clock clock;

    public UserAccounts(UserRepository users, PasswordEncoder passwords, SyncEngine engine, JdbcRecordStore store, Clock clock) {
        this.users = users;
        this.passwords = passwords;
        this.engine = engine;
        this.store = store;
        this.clock = clock;
    }

    public static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    /** Tworzy użytkownika i jego Skrzynkę. */
    @Transactional
    public UserRepository.UserRow create(String email, String password, String displayName, String role) {
        String normalized = normalizeEmail(email);
        if (users.findByEmail(normalized).isPresent()) {
            throw ApiException.conflict("email_taken", "Konto z tym adresem e-mail już istnieje");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        UUID id = UuidV7.next(now);
        UUID inbox = UuidV7.next(now);
        UserRepository.UserRow row = new UserRepository.UserRow(id, normalized, displayName.trim(),
                passwords.encode(password), role, inbox, now);
        users.insert(row);
        engine.createInbox(id, inbox);
        return row;
    }

    @Transactional
    public UserRepository.UserRow rename(UUID userId, String displayName) {
        String name = displayName.trim();
        if (name.isEmpty()) throw ApiException.badRequest("validation_failed", "Nazwa nie może być pusta");
        users.updateDisplayName(userId, name);
        engine.renameMember(userId, name);
        return users.findById(userId).orElseThrow();
    }

    @Transactional
    public void changePassword(UUID userId, String current, String next) {
        requirePassword(userId, current);
        users.updatePasswordHash(userId, passwords.encode(next));
    }

    /** Usuwa na zawsze wszystkie notatki i notatniki użytkownika; konto, Skrzynka i cudze notatniki zostają. */
    @Transactional
    public void eraseData(UUID userId, String password) {
        requirePassword(userId, password);
        store.lockForWrite();
        store.eraseOwned(userId, clock.instant().truncatedTo(ChronoUnit.MILLIS));
    }

    private void requirePassword(UUID userId, String password) {
        if (!passwords.matches(password, users.findById(userId).orElseThrow().passwordHash())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "validation_failed", "Obecne hasło jest nieprawidłowe");
        }
    }
}
