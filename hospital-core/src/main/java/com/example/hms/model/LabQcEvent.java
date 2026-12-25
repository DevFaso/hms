package com.example.hms.model;

import com.example.hms.enums.LabQcEventLevel;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(
    name = "qc_events",
    schema = "lab",
    indexes = {
        @Index(name = "idx_qc_events_hospital",    columnList = "hospital_id"),
        @Index(name = "idx_qc_events_testdef",     columnList = "test_definition_id"),
        @Index(name = "idx_qc_events_recorded_at", columnList = "recorded_at")
    }
)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
@ToString(exclude = {"testDefinition"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class LabQcEvent extends BaseEntity {

    @NotNull
    @Column(name = "hospital_id", nullable = false)
    private UUID hospitalId;

    /** Instrument/analyzer identifier (e.g. device serial or logical name). */
    @Column(name = "analyzer_id", length = 100)
    private String analyzerId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "test_definition_id",
        foreignKey = @ForeignKey(name = "fk_qc_event_testdef"))
    private LabTestDefinition testDefinition;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "qc_level", nullable = false, length = 30)
    private LabQcEventLevel qcLevel;

    @NotNull
    @Column(name = "measured_value", nullable = false, precision = 18, scale = 6)
    private BigDecimal measuredValue;

    @NotNull
    @Column(name = "expected_value", nullable = false, precision = 18, scale = 6)
    private BigDecimal expectedValue;

    @Column(name = "passed", nullable = false)
    @Builder.Default
    private boolean passed = false;

    @NotNull
    @Column(name = "recorded_at", nullable = false)
    @Builder.Default
    private LocalDateTime recordedAt = LocalDateTime.now();

    /** ID of the user who recorded this QC event. */
    @Column(name = "recorded_by_id")
    private UUID recordedById;

    @Column(name = "notes", length = 2048)
    private String notes;

    /** r63 D2304: the control material's lot number. */
    @Column(name = "lot_number", length = 100)
    private String lotNumber;

    /** r63 D2304: the operator's name as shown when the run was recorded. */
    @Column(name = "recorded_by_display", length = 255)
    private String recordedByDisplay;

    /** r63 D2304: the director's target mean this run was judged against (null: no target set). */
    @Column(name = "target_mean", precision = 18, scale = 6)
    private BigDecimal targetMean;

    /** r63 D2304: the director's target SD this run was judged against (null: no target set). */
    @Column(name = "target_sd", precision = 18, scale = 6)
    private BigDecimal targetSd;

    /** r63 D2304: WITHIN_2SD, OUTSIDE_2SD or OUTSIDE_3SD; null when no target was set. */
    @Column(name = "sd_flag", length = 20)
    private String sdFlag;

    /**
     * The Westgard rule this control broke when it was recorded (LabQcWestgardRules): 1_3S, 2_2S, R_4S or 4_1S
     * reject the run, 1_2S is the warning; null when it broke none or had no target.
     */
    @Column(name = "westgard_rule", length = 20)
    private String westgardRule;

    /**
     * QA r117 (V777): false when the control could not be judged: no target was set for the test and level, so
     * an acceptance has nothing to stand on. Such a run is neither passed nor failed: it never counts as a
     * conforming control and the release gate does not read it. True on every run recorded before V777.
     */
    @Column(name = "evaluable", nullable = false)
    @Builder.Default
    private boolean evaluable = true;

    /** QA r117 (V777): the lot of the target the run was read against, to show a control of another lot. */
    @Column(name = "target_lot_number", length = 100)
    private String targetLotNumber;

    /** The control's lot is not the lot the target was set for (both known). A warning, never a refusal. */
    public boolean isLotMismatch() {
        return lotNumber != null && targetLotNumber != null
            && !lotNumber.trim().equalsIgnoreCase(targetLotNumber.trim());
    }
}
