package com.dazzle.asklepios.repository;

import com.dazzle.asklepios.domain.CoverageLetterAttachment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface CoverageLetterAttachmentRepository extends JpaRepository<CoverageLetterAttachment, Long> {

    List<CoverageLetterAttachment> findByCoverageLetterIdAndDeletedAtIsNullOrderByCreatedDateDesc(
            Long coverageLetterId
    );

    Optional<CoverageLetterAttachment> findByIdAndDeletedAtIsNull(Long id);

    Optional<CoverageLetterAttachment> findByIdAndCoverageLetterIdAndDeletedAtIsNull(
            Long id,
            Long coverageLetterId
    );
}
