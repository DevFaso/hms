package com.example.hms.service.billing;

import com.example.hms.enums.LabTestDefinitionApprovalStatus;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.repository.LabTestDefinitionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * r96 (D-M2): the price list said "this test has no active version any more, relink it" on every price linked to a
 * test still in validation. Such a price links itself when the test is activated: only a lineage that was live
 * once, or a link naming nothing, is reported as retired.
 */
@DisplayName("r96 D-M2: a lab price linked to a test awaiting validation is not reported as retired")
class LabTestLineageLinkStateTest {

    private final LabTestDefinitionRepository repository = mock(LabTestDefinitionRepository.class);

    private UUID version(UUID supersedes, boolean active, LabTestDefinitionApprovalStatus status) {
        UUID id = UUID.randomUUID();
        LabTestDefinition definition = LabTestDefinition.builder().testCode("T").name("t").active(active)
            .approvalStatus(status).supersedesDefinitionId(supersedes).build();
        definition.setId(id);
        when(repository.findById(id)).thenReturn(Optional.of(definition));
        if (supersedes != null) {
            when(repository.findBySupersedesDefinitionId(supersedes)).thenReturn(List.of(definition));
        }
        return id;
    }

    @ParameterizedTest
    @EnumSource(value = LabTestDefinitionApprovalStatus.class,
        names = {"DRAFT", "PENDING_QA_REVIEW", "PENDING_DIRECTOR_APPROVAL", "APPROVED", "REJECTED"})
    void aTestThatNeverWasActiveIsAwaitingValidation(LabTestDefinitionApprovalStatus status) {
        UUID root = version(null, false, status);
        assertThat(LabTestLineage.linkState(root, repository)).isEqualTo(LabTestLineage.LinkState.AWAITING_VALIDATION);
        assertThat(LabTestLineage.hasActiveVersion(root, repository)).isFalse();
    }

    @Test
    void anActiveVersionAnywhereInTheLineageIsActive() {
        UUID root = version(null, false, LabTestDefinitionApprovalStatus.RETIRED);
        version(root, true, LabTestDefinitionApprovalStatus.ACTIVE);
        assertThat(LabTestLineage.linkState(root, repository)).isEqualTo(LabTestLineage.LinkState.ACTIVE);
    }

    @ParameterizedTest
    @EnumSource(value = LabTestDefinitionApprovalStatus.class, names = {"ACTIVE", "RETIRED"})
    void aTestThatWasLiveAndIsNoLongerIsRetired(LabTestDefinitionApprovalStatus status) {
        UUID root = version(null, false, status);
        assertThat(LabTestLineage.linkState(root, repository)).isEqualTo(LabTestLineage.LinkState.RETIRED);
    }

    @Test
    void aRetiredVersionWithANewOneStillInValidationIsRetired() {
        UUID root = version(null, false, LabTestDefinitionApprovalStatus.RETIRED);
        version(root, false, LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
        assertThat(LabTestLineage.linkState(root, repository)).isEqualTo(LabTestLineage.LinkState.RETIRED);
    }

    @Test
    void aLinkThatNamesNothingIsRetired() {
        when(repository.findById(any())).thenReturn(Optional.empty());
        assertThat(LabTestLineage.linkState(UUID.randomUUID(), repository)).isEqualTo(LabTestLineage.LinkState.RETIRED);
        assertThat(LabTestLineage.linkState(null, repository)).isEqualTo(LabTestLineage.LinkState.RETIRED);
    }
}
