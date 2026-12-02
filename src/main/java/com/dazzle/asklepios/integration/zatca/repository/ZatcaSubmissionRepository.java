package com.dazzle.asklepios.integration.zatca.repository;

import com.dazzle.asklepios.integration.zatca.domain.ZatcaSubmission;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface ZatcaSubmissionRepository extends JpaRepository<ZatcaSubmission, Long> {

    Optional<ZatcaSubmission> findFirstByClaimRequestIdOrderByIdDesc(Long claimRequestId);

    List<ZatcaSubmission> findByClaimRequestIdIn(Collection<Long> claimRequestIds);

    boolean existsByFinancialDocumentIdAndDocNumAndClaimRequestIdNot(
            Long financialDocumentId,
            String docNum,
            Long claimRequestId
    );
}
