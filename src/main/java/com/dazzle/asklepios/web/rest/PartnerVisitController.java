package com.dazzle.asklepios.web.rest;

import com.dazzle.asklepios.integration.encounterexport.VisitExportService;
import com.dazzle.asklepios.integration.encounterexport.VisitExportService.PulledVisit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Closed visits for consumers that pull them on a schedule (the partner's job, the AI). Same JSON as the
 * shared-folder file. Usual user token for now (internal use); the caller keeps the last {@code changeSeq} it read
 * and asks for what came after it. A visit closed again after an amendment comes again with a higher changeSeq.
 * <pre>
 *   GET  /api/patient/partner/visits?after=0&amp;limit=50     visits closed or changed after a change number
 *   GET  /api/patient/partner/visits/{encounterId}           one visit
 *   POST /api/patient/partner/visits/{encounterId}/ack?consumer=apex&amp;changeSeq=12   "taken" (optional)
 * </pre>
 */
@RestController
@RequestMapping("/api/patient/partner/visits")
public class PartnerVisitController {

    private static final Logger LOG = LoggerFactory.getLogger(PartnerVisitController.class);

    private final VisitExportService visits;

    public PartnerVisitController(VisitExportService visits) {
        this.visits = visits;
    }

    @GetMapping
    public ResponseEntity<VisitPage> after(@RequestParam(defaultValue = "0") long after,
                                           @RequestParam(defaultValue = "50") int limit) {
        LOG.debug("REST partner visits after={} limit={}", after, limit);
        List<PulledVisit> page = visits.visitsAfter(after, limit);
        long next = page.isEmpty() ? after : page.get(page.size() - 1).changeSeq();
        return ResponseEntity.ok(new VisitPage(page, next, page.size()));
    }

    @GetMapping("/{encounterId}")
    public ResponseEntity<PulledVisit> one(@PathVariable Long encounterId) {
        return ResponseEntity.of(visits.visit(encounterId));
    }

    @PostMapping("/{encounterId}/ack")
    public ResponseEntity<Void> acknowledge(@PathVariable Long encounterId,
                                            @RequestParam(defaultValue = "default") String consumer,
                                            @RequestParam(required = false) Long changeSeq) {
        LOG.debug("REST partner visit ack encounterId={} consumer={} changeSeq={}", encounterId, consumer, changeSeq);
        return visits.acknowledge(encounterId, consumer, changeSeq)
                ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    /** {@code nextAfter}: send it as {@code after} next time (unchanged when nothing new). */
    public record VisitPage(List<PulledVisit> visits, long nextAfter, int count) {}
}
