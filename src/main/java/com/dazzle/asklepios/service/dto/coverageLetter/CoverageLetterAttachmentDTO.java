package com.dazzle.asklepios.service.dto.coverageLetter;

import com.dazzle.asklepios.domain.CoverageLetterAttachment;

import java.time.Instant;

public record CoverageLetterAttachmentDTO(
        Long id,
        Long coverageLetterId,
        String filename,
        String mimeType,
        Long sizeBytes,
        String details,
        Instant createdDate,
        String createdBy,
        String downloadUrl
) {

    public static CoverageLetterAttachmentDTO of(CoverageLetterAttachment entity, String downloadUrl) {
        return new CoverageLetterAttachmentDTO(
                entity.getId(),
                entity.getCoverageLetterId(),
                entity.getFilename(),
                entity.getMimeType(),
                entity.getSizeBytes(),
                entity.getDetails(),
                entity.getCreatedDate(),
                entity.getCreatedBy(),
                downloadUrl
        );
    }
}
