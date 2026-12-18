package io.github.stoicmonkie.campuswari.moderation;

import io.github.stoicmonkie.campuswari.abuse.RateLimits;
import io.github.stoicmonkie.campuswari.abuse.RateRule;
import io.github.stoicmonkie.campuswari.moderation.dto.CreateReportRequest;
import io.github.stoicmonkie.campuswari.moderation.dto.ReportCreatedResponse;
import io.github.stoicmonkie.campuswari.auth.ClientInfo;
import io.github.stoicmonkie.campuswari.common.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * {@code POST /api/reports}: any signed-in, verified student. The reporter is always the token's user. 201 for
 * a new report; 200 with the original if this reporter had already reported this target. Rate limited per
 * account (the per-address filter only covers {@code /api/auth}).
 */
@RestController
public class ReportController {

    private final ReportService reports;
    private final RateLimits limits;

    public ReportController(ReportService reports, RateLimits limits) {
        this.reports = reports;
        this.limits = limits;
    }

    @PostMapping("/api/reports")
    public ResponseEntity<ReportCreatedResponse> create(@AuthenticationPrincipal Jwt jwt,
                                                        @Valid @RequestBody CreateReportRequest request,
                                                        HttpServletRequest http) {
        UUID userId = CurrentUser.id(jwt);
        limits.enforce(RateRule.REPORT_USER, "u:" + userId, ClientInfo.from(http));
        ReportService.Filed filed = reports.create(userId, request.targetType(), request.targetId(),
                request.reason(), request.details());
        return ResponseEntity.status(filed.isNew() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(new ReportCreatedResponse(filed.id(), filed.status()));
    }
}
