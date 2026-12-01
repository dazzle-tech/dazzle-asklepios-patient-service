package com.dazzle.asklepios.domain;

import com.dazzle.asklepios.client.setup.dto.FollowUpSetupDTO;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The first (index) visit and the follow ups linked to it. The follow up setup in force when the
 * episode started is copied here, so later setup changes do not affect running episodes. An episode
 * whose follow ups were all cancelled takes the setup in force again when a new follow up joins it.
 */
@Entity
@Table(name = "follow_up_episode")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = false, onlyExplicitlyIncluded = true)
public class FollowUpEpisode extends AbstractAuditingEntity<Long> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @EqualsAndHashCode.Include
    private Long id;

    @Column(name = "patient_id", nullable = false, updatable = false)
    private Long patientId;

    @Column(name = "index_encounter_id", nullable = false, updatable = false, unique = true)
    private Long indexEncounterId;

    @Column(name = "follow_up_setup_id", nullable = false)
    private Long followUpSetupId;

    /** CASH or INSURANCE */
    @Column(name = "billing_type", nullable = false, length = 30)
    private String billingType;

    @Column(name = "payor_id")
    private Long payorId;

    @Column(name = "department_id", nullable = false, updatable = false)
    private Long departmentId;

    @Column(name = "index_visit_date", nullable = false, updatable = false)
    private LocalDate indexVisitDate;

    @Column(name = "period_days", nullable = false)
    private Integer periodDays;

    @Column(name = "max_follow_ups", nullable = false)
    private Integer maxFollowUps;

    @Builder.Default
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "rules", columnDefinition = "jsonb", nullable = false)
    private List<FollowUpSetupDTO.Rule> rules = new ArrayList<>();

    @Builder.Default
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "visit_tiers", columnDefinition = "jsonb", nullable = false)
    private List<FollowUpSetupDTO.VisitTier> visitTiers = new ArrayList<>();

    /** Option chosen for a rule type, or {@code defaultOption} when the snapshot has none. */
    public String ruleOption(String ruleType, String defaultOption) {
        return rules == null ? defaultOption : rules.stream()
                .filter(r -> ruleType.equals(r.ruleType()))
                .map(FollowUpSetupDTO.Rule::ruleOption)
                .findFirst()
                .orElse(defaultOption);
    }
}
