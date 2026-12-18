package io.github.stoicmonkie.campuswari.media;

import io.github.stoicmonkie.campuswari.abuse.RateLimits;
import io.github.stoicmonkie.campuswari.abuse.RateRule;
import io.github.stoicmonkie.campuswari.auth.ClientInfo;
import io.github.stoicmonkie.campuswari.common.CurrentUser;
import io.github.stoicmonkie.campuswari.media.dto.CreateUploadRequest;
import io.github.stoicmonkie.campuswari.media.dto.UploadResponse;
import io.github.stoicmonkie.campuswari.media.dto.UploadTicketResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Two steps: {@code POST /api/uploads} returns a one-shot URL to PUT the file to; after uploading, the client calls
 * {@code POST /api/uploads/{id}/complete}, and the server validates and re-encodes the image. The API itself never
 * carries the file. The caller is always the token's subject.
 */
@RestController
public class UploadController {

    private final UploadService uploads;
    private final RateLimits limits;

    public UploadController(UploadService uploads, RateLimits limits) {
        this.uploads = uploads;
        this.limits = limits;
    }

    @PostMapping("/api/uploads")
    public ResponseEntity<UploadTicketResponse> create(@AuthenticationPrincipal Jwt jwt,
                                                       @Valid @RequestBody CreateUploadRequest request,
                                                       HttpServletRequest http) {
        UUID userId = CurrentUser.id(jwt);
        limits.enforce(RateRule.UPLOAD_USER, "u:" + userId, ClientInfo.from(http));
        UploadService.Ticket t = uploads.requestUpload(userId, request.purpose(), request.contentType(), request.size());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new UploadTicketResponse(t.uploadId(), t.method(), t.uploadUrl(), t.headers(), t.expiresAt()));
    }

    @PostMapping("/api/uploads/{id}/complete")
    public UploadResponse complete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, HttpServletRequest http) {
        UUID userId = CurrentUser.id(jwt);
        limits.enforce(RateRule.UPLOAD_USER, "u:" + userId, ClientInfo.from(http));
        UploadService.State s = uploads.complete(userId, id);
        return new UploadResponse(s.id(), s.status().name(), s.purpose().name(), s.url(), s.width(), s.height());
    }
}
