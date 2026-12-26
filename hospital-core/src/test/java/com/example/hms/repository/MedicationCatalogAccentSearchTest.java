package com.example.hms.repository;

import com.example.hms.enums.MedicationDispensingClass;
import com.example.hms.model.Hospital;
import com.example.hms.model.medication.MedicationCatalogItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R101-01: the medication catalogue search ignores accents and case, through Hibernate: "artem", "Paracet"
 * and "lumef" found nothing, so prescribers fell back to free text (no dose check).
 */
@DataJpaTest
@ActiveProfiles("test")
class MedicationCatalogAccentSearchTest {

    @Autowired
    private MedicationCatalogItemRepository repository;

    @Autowired
    private TestEntityManager entityManager;

    private UUID hospitalId;

    @BeforeEach
    void setUp() {
        Hospital hospital = entityManager.persist(Hospital.builder()
            .name("Hospital MCS").code("MCS-A").city("Ville").state("Region").country("Pays")
            .address("1 Main St").email("mcs-a@facility.test").active(true).build());
        hospitalId = hospital.getId();
        item(hospital, "Artéméther + Luméfantrine 20/120 mg", "Artéméther-luméfantrine", "Riamet", "P01BF01");
        item(hospital, "Paracétamol 500 mg", "Paracétamol", "Doliprane", "N02BE01");
        item(hospital, "Amoxicilline 500 mg", "Amoxicilline", null, "J01CA04");
        item(null, "Céfixime 200 mg", "Céfixime", null, "J01DD08");
        // Review of #1671: a stored name with two spaces, as a supplier's list sometimes has it.
        item(hospital, "Co-trimoxazole  480 mg", "Sulfaméthoxazole + triméthoprime", null, "J01EE01");
        entityManager.flush();
        entityManager.clear();
    }

    private void item(Hospital hospital, String nameFr, String generic, String brand, String atc) {
        entityManager.persist(MedicationCatalogItem.builder().hospital(hospital).nameFr(nameFr).genericName(generic)
            .brandName(brand).atcCode(atc).form("TABLET").active(true).build());
    }

    @ParameterizedTest(name = "« {0} » finds {1}")
    @CsvSource({
        "artem, Artéméther + Luméfantrine 20/120 mg",
        "Artem, Artéméther + Luméfantrine 20/120 mg",
        "ARTEMETHER, Artéméther + Luméfantrine 20/120 mg",
        "Artém, Artéméther + Luméfantrine 20/120 mg",
        "lumef, Artéméther + Luméfantrine 20/120 mg",
        "luméf, Artéméther + Luméfantrine 20/120 mg",
        "Paracet, Paracétamol 500 mg",
        "PARACÉT, Paracétamol 500 mg",
        "paracetamol 500, Paracétamol 500 mg",
        "dolipr, Paracétamol 500 mg",
        "n02be, Paracétamol 500 mg",
    })
    void theHospitalSearchIgnoresAccentsAndCase(String typed, String found) {
        assertThat(names(repository.searchByHospital(hospitalId, typed, PageRequest.of(0, 20)).getContent()))
            .containsExactly(found);
        assertThat(names(repository.searchAllActive(typed, PageRequest.of(0, 20)).getContent()))
            .containsExactly(found);
        assertThat(names(repository.searchActiveByOwner(hospitalId, "HOSPITAL", typed, PageRequest.of(0, 20))
            .getContent())).containsExactly(found);
    }

    /** Review of #1671: an exact name pasted with its two spaces finds the row stored with them, as before the fold. */
    @Test
    void anExactNamePastedWithItsSpacesStillFindsTheRow() {
        assertThat(names(repository.searchByHospital(hospitalId, "Co-trimoxazole  480", PageRequest.of(0, 20)).getContent()))
            .containsExactly("Co-trimoxazole  480 mg");
        assertThat(names(repository.searchByHospital(hospitalId, "CO-TRIMOXAZOLE  480 MG", PageRequest.of(0, 20)).getContent()))
            .containsExactly("Co-trimoxazole  480 mg");
    }

    @ParameterizedTest(name = "the national list: « {0} »")
    @CsvSource({"cefix", "Céfix", "CEFIXIME"})
    void theOwnerSearchIgnoresAccentsOnTheNationalList(String typed) {
        assertThat(names(repository.searchActiveByOwner(hospitalId, "NATIONAL", typed, PageRequest.of(0, 20))
            .getContent())).containsExactly("Céfixime 200 mg");
    }

    @ParameterizedTest(name = "« {0} » is matched as typed")
    @CsvSource({"%", "_", "zzz"})
    void aWildcardTypedIsMatchedLiterally(String typed) {
        assertThat(repository.searchByHospital(hospitalId, typed, PageRequest.of(0, 20)).getContent()).isEmpty();
    }

    /** Review of #1812: the « unclassified only » filter narrows within the scope, the owner and the search. */
    @Test
    void theDispensingClassFilterCombinesWithTheOwnerAndTheSearch() {
        Hospital other = entityManager.persist(Hospital.builder()
            .name("Hospital MCS B").code("MCS-B").city("Ville").state("Region").country("Pays")
            .address("2 Main St").email("mcs-b@facility.test").active(true).build());
        item(other, "Paracétamol 1 g", "Paracétamol", null, "N02BE01");
        entityManager.persist(MedicationCatalogItem.builder().hospital(entityManager.find(Hospital.class, hospitalId))
            .nameFr("Paracétamol codéiné").genericName("Paracétamol + codéine").atcCode("N02AJ06").form("TABLET")
            .active(true).dispensingClass(MedicationDispensingClass.PRESCRIPTION_ONLY).build());
        entityManager.flush();
        entityManager.clear();
        PageRequest page = PageRequest.of(0, 20);
        MedicationDispensingClass unclassified = MedicationDispensingClass.UNCLASSIFIED;

        // The search: the classified entry and the other hospital's are left out.
        assertThat(names(repository.searchActiveByDispensingClass(hospitalId, unclassified, null, "paracet", page)
            .getContent())).containsExactly("Paracétamol 500 mg");
        // The owner: the national list only, or the hospital's own only.
        assertThat(names(repository.searchActiveByDispensingClass(hospitalId, unclassified, "NATIONAL", null, page)
            .getContent())).containsExactly("Céfixime 200 mg");
        assertThat(names(repository.searchActiveByDispensingClass(hospitalId, unclassified, "HOSPITAL", " ", page)
            .getContent())).containsExactly("Amoxicilline 500 mg", "Artéméther + Luméfantrine 20/120 mg",
                "Co-trimoxazole  480 mg", "Paracétamol 500 mg");
        assertThat(names(repository.searchActiveByDispensingClass(hospitalId,
            MedicationDispensingClass.PRESCRIPTION_ONLY, null, null, page).getContent()))
            .containsExactly("Paracétamol codéiné");

        // The onboarding step counts what the hospital's administrator can classify: its own, never the national list.
        assertThat(repository.countActiveOwnedBy(hospitalId)).isEqualTo(5);
        assertThat(repository.countActiveOwnedByAndDispensingClass(hospitalId, unclassified)).isEqualTo(4);
    }

    private static List<String> names(List<MedicationCatalogItem> items) {
        return items.stream().map(MedicationCatalogItem::getNameFr).toList();
    }
}
