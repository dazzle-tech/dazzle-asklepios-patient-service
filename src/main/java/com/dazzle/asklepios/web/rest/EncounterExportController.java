package com.dazzle.asklepios.web.rest;

import com.dazzle.asklepios.integration.encounterexport.EncounterExportBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** The whole visit as one JSON document (internal use for now; usual user token). */
@RestController
@RequestMapping("/api/patient")
public class EncounterExportController {

    private static final Logger LOG = LoggerFactory.getLogger(EncounterExportController.class);

    private final EncounterExportBuilder builder;

    public EncounterExportController(EncounterExportBuilder builder) {
        this.builder = builder;
    }

    @GetMapping("/encounter/{id}/export")
    public ResponseEntity<Map<String, Object>> export(@PathVariable Long id) {
        LOG.debug("REST export encounter id={}", id);
        return ResponseEntity.ok(builder.build(id));
    }
}
