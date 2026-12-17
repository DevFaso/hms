package com.example.hms.repository;

import com.example.hms.enums.FacilityType;
import com.example.hms.enums.HospitalLifecycleState;
import com.example.hms.enums.ProviderVerificationStatus;
import com.example.hms.model.Hospital;
import com.example.hms.model.provider.ProviderVerification;
import com.example.hms.repository.provider.ProviderVerificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R101-01, the siblings of the catalogue search: a typed hospital or organisation search finds a name, a
 * city or a state whatever its accents and letter case ("segou" finds "Ségou"), and a typed {@code %} or
 * {@code _} is a letter, not a wildcard. Before, each compared {@code LOWER(column) LIKE}, which folds the case
 * and nothing else. All names here are invented.
 */
@TenantScopedDataJpaTest
@Import(PatientIndexSearchTest.JpaConfig.class)
@DisplayName("Hospitals and provider organisations found whatever their accents")
class OrganisationAccentSearchTest {

    protected static final PageRequest FIRST_PAGE = PageRequest.of(0, 20);
    protected static final Set<FacilityType> PROVIDERS = EnumSet.of(FacilityType.PHARMACY, FacilityType.LABORATORY);

    @Autowired protected HospitalRepository hospitals;
    @Autowired protected ProviderVerificationRepository verifications;
    @Autowired protected TestEntityManager em;

    @BeforeEach
    void seed() {
        hospital("Hôpital Régional Fictif", "HRF-01", "Ségou", "Kéniéba", FacilityType.HOSPITAL);
        hospital("Clinique Étoile Fictive", "CEF-02", "Bobo", "Hauts-Bassins", FacilityType.HOSPITAL);
        hospital("Centre 100% Fictif", "CPF-03", "Ville", "Région", FacilityType.HOSPITAL);
        Hospital pharmacy = hospital("Pharmacie Sainte-Hélène Fictive", "PSH-04", "Dédougou", "Boucle",
            FacilityType.PHARMACY);
        Hospital laboratory = hospital("Laboratoire Fictif", "LAB-05", "Ville", "Région", FacilityType.LABORATORY);
        verification(pharmacy, "Pharmacie Hélène SARL", "Dédougou", ProviderVerificationStatus.VERIFIED);
        verification(laboratory, "Analyses Médicales SA", "Fada N'Gourma", ProviderVerificationStatus.SUBMITTED);
        em.flush();
        em.clear();
    }

    protected Hospital hospital(String name, String code, String city, String state, FacilityType type) {
        Hospital hospital = HospitalFixtures.hospital(null, name, code);
        hospital.setCity(city);
        hospital.setState(state);
        hospital.setFacilityType(type);
        hospital.setActive(true);
        hospital.setLifecycleState(HospitalLifecycleState.ACTIVE);
        return em.persist(hospital);
    }

    protected void verification(Hospital facility, String legalName, String city, ProviderVerificationStatus status) {
        ProviderVerification v = new ProviderVerification();
        v.setHospital(facility);
        v.setStatus(status);
        v.setLegalName(legalName);
        v.setLegalStructure("SARL");
        v.setRccmNumber("RCCM-" + facility.getCode());
        v.setIfuNumber("IFU-" + facility.getCode());
        v.setCnssNumber("CNSS-" + facility.getCode());
        v.setAddressCity(city);
        v.setAddressRegion("Région");
        v.setCompanyPhone("+22625000000");
        v.setManagerName("Gérant fictif");
        v.setManagerTitle("Gérant");
        v.setBusinessStartedOn(LocalDate.of(2020, 1, 1));
        v.setLicenceNumber("LIC-" + facility.getCode());
        v.setLicenceAuthority("DGPML");
        v.setResponsibleProfessionalName("Responsable fictif");
        v.setResponsibleProfessionalRegistration("ORDRE-" + facility.getCode());
        v.setIfuMatchesRccm(true);
        v.setCnssMatchesRccm(true);
        em.persist(v);
    }

    protected static List<String> names(List<Hospital> found) {
        return found.stream().map(Hospital::getName).toList();
    }

    // ── HospitalRepository ─────────────────────────────────────────────────

    @ParameterizedTest(name = "the typeahead: « {0} »")
    @ValueSource(strings = {"hopital", "HOPITAL", "Hôpital reg", "hopital régional"})
    void theTypeaheadFindsTheStartOfANameWhateverItsAccents(String typed) {
        assertThat(names(hospitals.searchHospitals(typed, null, null, true, FIRST_PAGE).getContent()))
            .containsExactly("Hôpital Régional Fictif");
    }

    /**
     * QA R108-02: the bed board's « Filtrer par hôpital » found a hospital only by the start of its full name
     * (a prefix match on the name alone). Any word of the name, or the code, finds it, accents and case aside.
     */
    @ParameterizedTest(name = "the typeahead finds a word or the code: « {0} »")
    @ValueSource(strings = {"regional", "RÉGIONAL fictif", "fictif", "hrf", "HRF-01", "f-01"})
    void theTypeaheadFindsAnyWordOfTheNameOrTheCode(String typed) {
        assertThat(names(hospitals.searchHospitals(typed, null, null, true, FIRST_PAGE).getContent()))
            .contains("Hôpital Régional Fictif");
    }

    @Test
    void theTypeaheadNarrowsOnAWordOrACodeAndKeepsItsOrder() {
        assertThat(names(hospitals.searchHospitals("etoile", null, null, true, FIRST_PAGE).getContent()))
            .containsExactly("Clinique Étoile Fictive");
        assertThat(names(hospitals.searchHospitals("cef", null, null, true, FIRST_PAGE).getContent()))
            .as("a code").containsExactly("Clinique Étoile Fictive");
        assertThat(names(hospitals.searchHospitals("fict", null, null, true, FIRST_PAGE).getContent()))
            .as("clinical hospitals only, by name").containsExactly(
                "Centre 100% Fictif", "Clinique Étoile Fictive", "Hôpital Régional Fictif");
        assertThat(hospitals.searchHospitals("psh", null, null, true, FIRST_PAGE).getContent())
            .as("a pharmacy's code is no hospital").isEmpty();
    }

    @Test
    void theTypeaheadFiltersByCityAndStateWhateverTheirAccents() {
        assertThat(names(hospitals.searchHospitals(null, "segou", null, true, FIRST_PAGE).getContent()))
            .containsExactly("Hôpital Régional Fictif");
        assertThat(names(hospitals.searchHospitals(null, null, "KENIEBA", true, FIRST_PAGE).getContent()))
            .containsExactly("Hôpital Régional Fictif");
        assertThat(names(hospitals.searchHospitals(null, null, "ssin", true, FIRST_PAGE).getContent()))
            .as("a piece of the state").containsExactly("Clinique Étoile Fictive");
    }

    @Test
    void aTypedWildcardIsALetter() {
        assertThat(names(hospitals.searchHospitals("centre 100%", null, null, true, FIRST_PAGE).getContent()))
            .containsExactly("Centre 100% Fictif");
        assertThat(hospitals.searchHospitals("c%", null, null, true, FIRST_PAGE).getContent())
            .as("a % typed first is no wildcard").isEmpty();
        assertThat(hospitals.searchHospitals("_opital", null, null, true, FIRST_PAGE).getContent())
            .as("an _ typed first is no wildcard").isEmpty();
    }

    @Test
    void theListWithDepartmentsFindsANameCodeOrCityWhateverTheirAccents() {
        assertThat(names(hospitals.findAllWithDepartments("regional", null))).containsExactly("Hôpital Régional Fictif");
        assertThat(names(hospitals.findAllWithDepartments("SEGOU", null))).containsExactly("Hôpital Régional Fictif");
        assertThat(names(hospitals.findAllWithDepartments("cef-0", null))).containsExactly("Clinique Étoile Fictive");
        assertThat(names(hospitals.findAllWithDepartments("0%", null))).containsExactly("Centre 100% Fictif");
        assertThat(hospitals.findAllWithDepartments("", null)).as("a blank query lists them all").hasSize(3);
    }

    @Test
    void theHospitalListFiltersByCityAndStateWhateverTheirAccents() {
        assertThat(names(hospitals.findAllForFilters(null, null, "SÉGOU", null))).containsExactly("Hôpital Régional Fictif");
        assertThat(names(hospitals.findAllForFilters(null, null, null, "keniéba"))).containsExactly("Hôpital Régional Fictif");
        assertThat(names(hospitals.findAllForFilters(null, null, null, null))).hasSize(3);
        assertThat(names(hospitals.findAllForFiltersByFacilityType(FacilityType.PHARMACY, null, null, "dedougou", null)))
            .containsExactly("Pharmacie Sainte-Hélène Fictive");
        assertThat(names(hospitals.findAllForFiltersByFacilityType(FacilityType.PHARMACY, null, null, null, "BOUCLE")))
            .containsExactly("Pharmacie Sainte-Hélène Fictive");
    }

    // ── ProviderVerificationRepository ─────────────────────────────────────

    @ParameterizedTest(name = "the super-admin search: « {0} »")
    @ValueSource(strings = {"helene", "HÉLÈNE", "sainte-helene", "dedougou", "psh-0"})
    void theOrganisationSearchFindsANameLegalNameOrCityWhateverItsAccents(String typed) {
        assertThat(verifications.searchLatestByFacilityTypes(PROVIDERS, null,
                com.example.hms.utility.PatientMatchKeys.textContainsPattern(typed), FIRST_PAGE).getContent())
            .extracting(v -> v.getHospital().getName()).containsExactly("Pharmacie Sainte-Hélène Fictive");
    }

    @Test
    void theOrganisationSearchFindsTheLegalNameAndCityOfAnotherProvider() {
        assertThat(verifications.searchLatestByFacilityTypes(PROVIDERS, null,
                com.example.hms.utility.PatientMatchKeys.textContainsPattern("medicales"), FIRST_PAGE).getContent())
            .extracting(ProviderVerification::getLegalName).containsExactly("Analyses Médicales SA");
        assertThat(verifications.searchLatestByFacilityTypes(PROVIDERS, null,
                com.example.hms.utility.PatientMatchKeys.textContainsPattern("fada n'g"), FIRST_PAGE).getContent())
            .extracting(ProviderVerification::getAddressCity).containsExactly("Fada N'Gourma");
    }

    @Test
    void theProviderDirectoryFindsANameWhateverItsAccents() {
        assertThat(verifications.findDirectory(PROVIDERS,
                com.example.hms.utility.PatientMatchKeys.textContainsPattern("HELENE"), FIRST_PAGE))
            .extracting(v -> v.getHospital().getName()).containsExactly("Pharmacie Sainte-Hélène Fictive");
        assertThat(verifications.findDirectory(PROVIDERS, null, FIRST_PAGE))
            .as("no name: every verified provider").hasSize(1);
    }
}
