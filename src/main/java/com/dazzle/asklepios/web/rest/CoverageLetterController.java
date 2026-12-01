package com.dazzle.asklepios.web.rest;

import com.dazzle.asklepios.service.CoverageLetterAttachmentService;
import com.dazzle.asklepios.service.CoverageLetterService;
import com.dazzle.asklepios.service.dto.coverageLetter.CoverageLetterAttachmentDTO;
import com.dazzle.asklepios.service.dto.coverageLetter.CoverageLetterDTO;
import com.dazzle.asklepios.service.dto.coverageLetter.CoverageLetterSaveDTO;
import com.dazzle.asklepios.web.rest.Helper.PaginationUtil;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;

/** Coverage letters (instant contracts) and their documents. */
@RestController
@RequestMapping("/api/patient/coverage-letters")
@RequiredArgsConstructor
public class CoverageLetterController {

    private final CoverageLetterService coverageLetterService;
    private final CoverageLetterAttachmentService coverageLetterAttachmentService;

    @PostMapping
    public ResponseEntity<CoverageLetterDTO> create(@Valid @RequestBody CoverageLetterSaveDTO dto) {
        CoverageLetterDTO created = coverageLetterService.create(dto);
        return ResponseEntity
                .created(URI.create("/api/patient/coverage-letters/" + created.id()))
                .body(created);
    }

    @PutMapping("/{id}")
    public ResponseEntity<CoverageLetterDTO> update(
            @PathVariable Long id,
            @Valid @RequestBody CoverageLetterSaveDTO dto
    ) {
        return ResponseEntity.ok(coverageLetterService.update(id, dto));
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<CoverageLetterDTO> cancel(@PathVariable Long id) {
        return ResponseEntity.ok(coverageLetterService.cancel(id));
    }

    @GetMapping("/{id}")
    public ResponseEntity<CoverageLetterDTO> get(@PathVariable Long id) {
        return ResponseEntity.ok(coverageLetterService.get(id));
    }

    @GetMapping("/patient/{patientId}")
    public ResponseEntity<List<CoverageLetterDTO>> findByPatient(
            @PathVariable Long patientId,
            @ParameterObject Pageable pageable
    ) {
        Page<CoverageLetterDTO> page = coverageLetterService.findByPatient(patientId, pageable);
        HttpHeaders headers = PaginationUtil.generatePaginationHttpHeaders(
                ServletUriComponentsBuilder.fromCurrentRequest(),
                page
        );
        return new ResponseEntity<>(page.getContent(), headers, HttpStatus.OK);
    }

    /** Letters the patient can be registered on: active and valid on the date (today by default). */
    @GetMapping("/patient/{patientId}/usable")
    public ResponseEntity<List<CoverageLetterDTO>> findUsable(
            @PathVariable Long patientId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        return ResponseEntity.ok(coverageLetterService.findUsable(patientId, date));
    }

    @PostMapping(value = "/{id}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<CoverageLetterAttachmentDTO> uploadAttachment(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "details", required = false) String details
    ) {
        return ResponseEntity.ok(coverageLetterAttachmentService.upload(id, file, details));
    }

    @GetMapping("/{id}/attachments")
    public ResponseEntity<List<CoverageLetterAttachmentDTO>> listAttachments(@PathVariable Long id) {
        return ResponseEntity.ok(coverageLetterAttachmentService.list(id));
    }

    @GetMapping("/attachments/{attachmentId}/file")
    public ResponseEntity<byte[]> downloadAttachment(@PathVariable Long attachmentId) {
        return coverageLetterAttachmentService.downloadFile(attachmentId);
    }

    @DeleteMapping("/attachments/{attachmentId}")
    public ResponseEntity<Void> deleteAttachment(@PathVariable Long attachmentId) {
        coverageLetterAttachmentService.softDelete(attachmentId);
        return ResponseEntity.noContent().build();
    }
}
