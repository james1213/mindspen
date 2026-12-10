package app.mindspen.server.blob;

import java.io.IOException;
import java.nio.file.Path;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import app.mindspen.server.error.ApiException;
import app.mindspen.server.security.Caller;

@RestController
@RequestMapping("/api/v1/blobs/{sha256}")
public class BlobController {

    private static final CacheControl IMMUTABLE = CacheControl.maxAge(java.time.Duration.ofDays(365)).cachePrivate().immutable();

    private final BlobService blobs;

    public BlobController(BlobService blobs) {
        this.blobs = blobs;
    }

    @RequestMapping(method = RequestMethod.HEAD)
    ResponseEntity<Void> exists(@AuthenticationPrincipal Jwt jwt, @PathVariable String sha256) {
        BlobService.requireValid(sha256);
        return blobs.canRead(Caller.from(jwt).userId(), sha256)
                ? ResponseEntity.ok().build()
                : ResponseEntity.notFound().build();
    }

    @GetMapping
    ResponseEntity<Resource> get(@AuthenticationPrincipal Jwt jwt, @PathVariable String sha256) {
        BlobService.requireValid(sha256);
        Path file = blobs.open(Caller.from(jwt).userId(), sha256).orElseThrow(ApiException::notFound);
        return ResponseEntity.ok()
                .cacheControl(IMMUTABLE)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(new FileSystemResource(file));
    }

    /** Treść musi mieć Content-Type application/octet-stream (inne typy → 415). */
    @PutMapping(consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    ResponseEntity<Void> put(@AuthenticationPrincipal Jwt jwt, @PathVariable String sha256, HttpServletRequest request)
            throws IOException {
        BlobService.requireValid(sha256);
        boolean created = blobs.put(Caller.from(jwt).userId(), sha256, request.getInputStream());
        return ResponseEntity.status(created ? HttpStatus.CREATED : HttpStatus.OK).build();
    }
}
