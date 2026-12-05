package com.example.hms.service.pharmacy.partner;

import com.example.hms.service.pharmacy.partner.PartnerSmsSensitiveCatalogue.Trigger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** K4-M3 rule (b): the one list of what never travels to a partner pharmacy by SMS (research note, 6.3). */
@DisplayName("Sensitive-medicine catalogue for partner SMS (K4-M3 rule (b))")
class PartnerSmsSensitiveCatalogueTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "J05AR03",  // tenofovir/emtricitabine (HIV, PrEP)
        "J05AF07",  // tenofovir disoproxil (HIV/HBV)
        "J05AJ03",  // dolutegravir
        "J05AX09",  // maraviroc
        "J05AP08",  // sofosbuvir (HCV)
        "L03AB11",  // peginterferon alfa
        "J04AB02",  // rifampicin
        "J04AK01",  // pyrazinamide
        "N05AH03",  // olanzapine
        "N05AN01",  // lithium
        "N05BA01",  // diazepam
        "N06AB03",  // fluoxetine
        "N07BC02",  // methadone
        "N07BB04",  // naltrexone
        "N02AX02",  // tramadol
        "R05DA04",  // codeine
        "G03AA07",  // levonorgestrel and ethinylestradiol
        "G03AC06",  // medroxyprogesterone
        "G03AD01",  // levonorgestrel, emergency
        "G03AD02",  // ulipristal
        "G02BA03",  // copper IUD with progestogen
        "G03XB01",  // mifepristone
        "G02AD06",  // misoprostol
        "A02BB01",  // misoprostol (ulcer code, same molecule)
        " j05ar03 " // case and spacing
    })
    void sensitiveAtcCodesAreRefused(String atc) {
        assertThat(PartnerSmsSensitiveCatalogue.check(false, List.of(atc), "x", List.of()))
            .isEqualTo(Trigger.ATC_CODE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"J01CA04", "N02BE01", "A10BA02", "C09AA05", "P01BF01", "J05AB01", "G03XB02"})
    void ordinaryAtcCodesPass(String atc) {
        // amoxicillin, paracetamol, metformin, ramipril, artemether/lumefantrine, aciclovir, a non-listed G03XB
        assertThat(PartnerSmsSensitiveCatalogue.check(false, List.of(atc), "x", List.of())).isEqualTo(Trigger.NONE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"B20", "B24.1", "Z21", "Z20.6", "B18.1", "A15.0", "A54.9", "N76.0", "F32.1", "F11.2",
        "Z30.0", "O04.9", "Z33.2", "z21"})
    void sensitiveDiagnosesRefuseEveryLine(String icd) {
        assertThat(PartnerSmsSensitiveCatalogue.check(false, List.of(), "Paracétamol", List.of("J45.9", icd)))
            .isEqualTo(Trigger.DIAGNOSIS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"J45.9", "I10", "E11.9", "B50.9", "Z20.8", "Z33.1", "A09", "N39.0", "O80"})
    void ordinaryDiagnosesPass(String icd) {
        assertThat(PartnerSmsSensitiveCatalogue.check(false, List.of(), "Paracétamol", List.of(icd)))
            .isEqualTo(Trigger.NONE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Ténofovir 300 mg", "TDF/3TC/DTG (Dolutégravir)", "Rifampicine + isoniazide",
        "Morphine sulfate", "Lévonorgestrel 1,5 mg", "Misoprostol 200 µg", "Carbonate de lithium",
        "AMITRIPTYLINE 25MG"})
    void uncodedSensitiveSubstancesAreCaughtByName(String name) {
        assertThat(PartnerSmsSensitiveCatalogue.check(false, List.of(), name, List.of()))
            .isEqualTo(Trigger.SUBSTANCE_NAME);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Amoxicilline 500 mg", "Paracétamol", "Artéméther-luméfantrine", "Metformine",
        "Sérum physiologique", "Fer + acide folique"})
    void ordinaryNamesPass(String name) {
        assertThat(PartnerSmsSensitiveCatalogue.check(false, List.of(), name, List.of())).isEqualTo(Trigger.NONE);
    }

    @Test
    void thePrescribersTickAloneIsEnough() {
        assertThat(PartnerSmsSensitiveCatalogue.check(true, List.of("J01CA04"), "Amoxicilline", List.of()))
            .isEqualTo(Trigger.PRESCRIBER_FLAG);
    }

    @Test
    void onlyAnAtcShapedCodeIsReadAsAnAtcCode() {
        assertThat(PartnerSmsSensitiveCatalogue.looksLikeAtc("J05AR03")).isTrue();
        assertThat(PartnerSmsSensitiveCatalogue.looksLikeAtc("N02A")).isTrue();
        assertThat(PartnerSmsSensitiveCatalogue.looksLikeAtc("MED-00123")).isFalse();
        assertThat(PartnerSmsSensitiveCatalogue.looksLikeAtc(null)).isFalse();
    }

    @Test
    void nullsAreHandled() {
        assertThat(PartnerSmsSensitiveCatalogue.check(false, null, null, null)).isEqualTo(Trigger.NONE);
    }
}
