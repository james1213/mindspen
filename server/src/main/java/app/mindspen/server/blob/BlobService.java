package app.mindspen.server.blob;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import app.mindspen.server.config.MindsPenProperties;
import app.mindspen.server.error.ApiException;

/**
 * Pliki na dysku, adresowane skrótem SHA-256 (ten sam plik zapisuje się raz).
 * Układ katalogów: {dir}/ab/cd/abcd…  (api/README.md, rozdział 7).
 */
@Service
public class BlobService {

    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");

    private final JdbcClient jdbc;
    private final Path root;
    private final long maxSize;
    private final Clock clock;

    public BlobService(JdbcClient jdbc, MindsPenProperties props, Clock clock) throws IOException {
        this.jdbc = jdbc;
        this.root = props.blobs().dir().toAbsolutePath();
        this.maxSize = props.blobs().maxSize().toBytes();
        this.clock = clock;
        Files.createDirectories(root.resolve("tmp"));
    }

    public static void requireValid(String sha256) {
        if (!SHA256.matcher(sha256).matches()) {
            throw ApiException.badRequest("validation_failed", "Skrót musi mieć 64 znaki hex małymi literami");
        }
    }

    Path path(String sha256) {
        return root.resolve(sha256.substring(0, 2)).resolve(sha256.substring(2, 4)).resolve(sha256);
    }

    /**
     * Dostęp ma ten, kto wysłał plik, oraz każdy, kto widzi żywy załącznik z tym skrótem
     * (jako plik albo miniaturę).
     */
    public boolean canRead(UUID userId, String sha256) {
        return jdbc.sql("""
                        select exists (select 1 from blobs where sha256 = ?) and (
                            exists (select 1 from blob_uploaders where sha256 = ? and user_id = ?)
                            or exists (
                                select 1 from records r
                                where r.entity = 'attachment' and not r.deleted
                                  and (r.data ->> 'sha256' = ? or r.data ->> 'thumbnailSha256' = ?)
                                  and (r.scope_notebook_id in (
                                          select m.scope_notebook_id from records m
                                          where m.entity = 'notebookMember' and m.member_user_id = ? and not m.deleted)
                                      or r.note_id in (
                                          select nm.note_id from records nm
                                          where nm.entity = 'noteMember' and nm.member_user_id = ? and not nm.deleted))))
                        """)
                .params(sha256, sha256, userId, sha256, sha256, userId, userId)
                .query(Boolean.class)
                .single();
    }

    public Optional<Path> open(UUID userId, String sha256) {
        if (!canRead(userId, sha256)) return Optional.empty();
        Path p = path(sha256);
        return Files.exists(p) ? Optional.of(p) : Optional.empty();
    }

    /**
     * Zapisuje plik, sprawdzając skrót i rozmiar w trakcie odczytu.
     *
     * @return true, jeśli plik był nowy (201); false, jeśli już istniał (200)
     */
    public boolean put(UUID userId, String sha256, InputStream in) {
        Path tmp = root.resolve("tmp").resolve(UUID.randomUUID() + ".part");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long size = 0;
            try (OutputStream out = Files.newOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    size += n;
                    if (size > maxSize) {
                        throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "payload_too_large",
                                "Plik jest większy niż " + maxSize / (1024 * 1024) + " MB");
                    }
                    digest.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
            }
            String actual = HexFormat.of().formatHex(digest.digest());
            if (!actual.equals(sha256)) {
                throw ApiException.badRequest("hash_mismatch", "Skrót SHA-256 pliku nie zgadza się z adresem");
            }
            boolean created = jdbc.sql("insert into blobs (sha256, size, created_at) values (?, ?, ?) on conflict do nothing")
                    .params(sha256, size, clock.instant().atOffset(ZoneOffset.UTC))
                    .update() > 0;
            Path target = path(sha256);
            if (created || !Files.exists(target)) {
                Files.createDirectories(target.getParent());
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
            jdbc.sql("insert into blob_uploaders (sha256, user_id) values (?, ?) on conflict do nothing")
                    .params(sha256, userId)
                    .update();
            return created;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // plik tymczasowy usunie sprzątanie
            }
        }
    }

    /** Usuwa plik z dysku (wiersz w bazie usuwa wywołujący). */
    public void deleteFile(String sha256) {
        try {
            Files.deleteIfExists(path(sha256));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
