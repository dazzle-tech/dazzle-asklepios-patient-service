package com.dazzle.asklepios.web.rest.vm.teleconsultation;

import com.dazzle.asklepios.domain.TeleconsultationCallLog;
import java.time.Instant;

public record TeleconsultationCallLogVM(
        Long id,
        Long requestId,
        String startedBy,
        Instant startedAt,
        String closedBy,
        Instant closedAt
) {
    public static TeleconsultationCallLogVM of(TeleconsultationCallLog log) {
        return new TeleconsultationCallLogVM(
                log.getId(),
                log.getRequest().getId(),
                log.getStartedBy(),
                log.getStartedAt(),
                log.getClosedBy(),
                log.getClosedAt()
        );
    }
}
