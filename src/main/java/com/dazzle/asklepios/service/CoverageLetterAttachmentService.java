package com.dazzle.asklepios.service;

import com.dazzle.asklepios.attachments.AttachmentProperties;
import com.dazzle.asklepios.config.Constants;
import com.dazzle.asklepios.domain.CoverageLetterAttachment;
import com.dazzle.asklepios.repository.CoverageLetterAttachmentRepository;
import com.dazzle.asklepios.repository.CoverageLetterRepository;
import com.dazzle.asklepios.security.SecurityUtils;
import com.dazzle.asklepios.service.dto.coverageLetter.CoverageLetterAttachmentDTO;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import com.dazzle.asklepios.web.rest.errors.NotFoundAlertException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/** Scanned referral / coverage letter documents. */
@Service
@RequiredArgsConstructor
public class CoverageLetterAttachmentService {

    private static final String ENTITY_NAME = "coverageLetterAttachment";
    private static final String FILE_URL = "/api/patient/coverage-letters/attachments/%d/file";

    private static final DateTimeFormatter YYYY =
            DateTimeFormatter.ofPattern("yyyy").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter MM =
            DateTimeFormatter.ofPattern("MM").withZone(ZoneOffset.UTC);

    private final CoverageLetterAttachmentRepository repository;
    private final CoverageLetterRepository coverageLetterRepository;
    private final AttachmentProperties props;
    private final AttachmentStorageService storage;

    @Transactional
    public CoverageLetterAttachmentDTO upload(Long coverageLetterId, MultipartFile file, String details) {
        requireLetter(coverageLetterId);
        if (file == null || file.isEmpty()) {
            throw new BadRequestAlertException("No file provided", ENTITY_NAME, "no_file");
        }

        String mime = file.getContentType() == null ? "application/octet-stream" : file.getContentType();
        long size = file.getSize();
        validateFile(mime, size);

        Instant now = Instant.now();
        String filename = originalName(file);
        String key = spaceKey(coverageLetterId, now, filename);
        try {
            storage.put(key, mime, size, file.getInputStream());
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Upload failed", ex);
        }

        String user = currentUser();
        CoverageLetterAttachment saved = repository.save(
                CoverageLetterAttachment.builder()
                        .coverageLetterId(coverageLetterId)
                        .spaceKey(key)
                        .filename(filename)
                        .mimeType(mime)
                        .sizeBytes(size)
                        .details(blankToNull(details))
                        .createdBy(user)
                        .createdDate(now)
                        .lastModifiedBy(user)
                        .lastModifiedDate(now)
                        .build()
        );
        return toDTO(saved);
    }

    @Transactional(readOnly = true)
    public List<CoverageLetterAttachmentDTO> list(Long coverageLetterId) {
        requireLetter(coverageLetterId);
        return repository.findByCoverageLetterIdAndDeletedAtIsNullOrderByCreatedDateDesc(coverageLetterId)
                .stream()
                .map(this::toDTO)
                .toList();
    }

    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> downloadFile(Long attachmentId) {
        CoverageLetterAttachment attachment = requireAttachment(attachmentId);
        byte[] bytes = storage.getBytes(attachment.getSpaceKey());
        String mime = blankToNull(attachment.getMimeType()) != null
                ? attachment.getMimeType()
                : MediaType.APPLICATION_OCTET_STREAM_VALUE;
        String filename = blankToNull(attachment.getFilename()) != null
                ? attachment.getFilename()
                : "attachment";

        return ResponseEntity.ok()
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "inline; filename=\"" + filename.replace("\"", "") + "\""
                )
                .contentType(MediaType.parseMediaType(mime))
                .contentLength(bytes.length)
                .body(bytes);
    }

    @Transactional
    public void softDelete(Long attachmentId) {
        CoverageLetterAttachment attachment = requireAttachment(attachmentId);
        attachment.setDeletedAt(Instant.now());
        attachment.setLastModifiedBy(currentUser());
        attachment.setLastModifiedDate(Instant.now());
        repository.save(attachment);
    }

    private CoverageLetterAttachment requireAttachment(Long attachmentId) {
        return repository.findByIdAndDeletedAtIsNull(attachmentId)
                .orElseThrow(() -> new NotFoundAlertException(
                        "Coverage letter attachment not found with id " + attachmentId,
                        ENTITY_NAME,
                        "notfound"
                ));
    }

    private void requireLetter(Long coverageLetterId) {
        if (coverageLetterId == null || !coverageLetterRepository.existsById(coverageLetterId)) {
            throw new NotFoundAlertException(
                    "Coverage letter not found with id " + coverageLetterId,
                    "coverageLetter",
                    "notfound"
            );
        }
    }

    private void validateFile(String mime, long size) {
        if (props.getAllowed() != null && !props.getAllowed().isEmpty() && !props.getAllowed().contains(mime)) {
            throw new BadRequestAlertException("Unsupported file type", ENTITY_NAME, "unsupported_type");
        }
        if (props.getMaxBytes() > 0 && size > props.getMaxBytes()) {
            throw new BadRequestAlertException("File too large", ENTITY_NAME, "too_large");
        }
    }

    private CoverageLetterAttachmentDTO toDTO(CoverageLetterAttachment entity) {
        return CoverageLetterAttachmentDTO.of(entity, FILE_URL.formatted(entity.getId()));
    }

    private static String spaceKey(Long coverageLetterId, Instant now, String filename) {
        return "coverage-letters/"
                + coverageLetterId
                + "/"
                + YYYY.format(now)
                + "/"
                + MM.format(now)
                + "/"
                + UUID.randomUUID()
                + "_"
                + filename;
    }

    private static String originalName(MultipartFile file) {
        String name = file.getOriginalFilename();
        if (name == null || name.isBlank()) {
            return "file";
        }
        return name.replaceAll("[^\\w.\\- ]", "_");
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static String currentUser() {
        return SecurityUtils.getCurrentUserLogin().orElse(Constants.SYSTEM);
    }
}
