package com.example.hms.security;

import com.example.hms.enums.HospitalLifecycleState;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.service.HospitalLifecycleStatusService;
import com.example.hms.service.OrganizationLifecycleStatusService;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA PC-2 (r123): the 423 of the tenant lifecycle gate tells the refused
 * member of staff which of their facilities is suspended and, when the person
 * who suspended it wrote one, the reason (the suspension window says the staff
 * are shown it), in the request's language. Nothing of a facility the caller
 * does not hold is ever read or named, and the refusal itself is unchanged:
 * the same requests are refused as before.
 */
@DisplayName("PC-2: a refused member of staff is told their facility is suspended")
class TenantBlockNoticeTest {

    private static final UUID MINE = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID MINE_TOO = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID NOT_MINE = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    private static final UUID ORG = UUID.randomUUID();

    private final OrganizationLifecycleStatusService organizations = mock(OrganizationLifecycleStatusService.class);
    private final HospitalLifecycleStatusService hospitals = mock(HospitalLifecycleStatusService.class);
    private final HospitalRepository repository = mock(HospitalRepository.class);
    private TenantLifecycleGate gate;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<HospitalRepository> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(repository);
        gate = new TenantLifecycleGate(organizations, hospitals, provider);
        when(organizations.getBlockedOrganizationIds()).thenReturn(Set.of());
        when(hospitals.getBlockedHospitalIds()).thenReturn(Set.of());
        MessageUtil.setMessageSource(TestMessageSources.bundles());
    }

    @AfterEach
    void tearDown() {
        MessageUtil.setMessageSource(null);
        LocaleContextHolder.resetLocaleContext();
    }

    private void stored(UUID id, String name, HospitalLifecycleState state, String reason) {
        HospitalRepository.LifecycleNotice row = mock(HospitalRepository.LifecycleNotice.class);
        when(row.getName()).thenReturn(name);
        when(row.getLifecycleState()).thenReturn(state);
        when(row.getSuspensionReason()).thenReturn(reason);
        when(repository.findLifecycleNoticeById(id)).thenReturn(Optional.of(row));
    }

    private static HospitalContext staffOf(UUID... hospitalIds) {
        return HospitalContext.builder()
            .permittedHospitalIds(Set.of(hospitalIds)).staffHospitalIds(Set.of(hospitalIds)).build();
    }

    // ------------------------------------------------------------------ what the gate tells

    @Test
    @DisplayName("the caller's suspended facility is named, with the reason it was suspended for")
    void namesTheSuspendedFacilityAndItsReason() {
        when(hospitals.getBlockedHospitalIds()).thenReturn(Set.of(MINE, NOT_MINE));
        stored(MINE, "Centre Test", HospitalLifecycleState.SUSPENDED, "  Contrat à renouveler ");

        TenantBlockNotice notice = gate.noticeFor(staffOf(MINE));

        assertThat(notice).isEqualTo(
            new TenantBlockNotice(TenantBlockNotice.HOSPITAL_SUSPENDED, "Centre Test", "Contrat à renouveler"));
        verify(repository, never()).findLifecycleNoticeById(NOT_MINE);
    }

    @Test
    @DisplayName("someone who works at two facilities, one suspended: that one is named (and the account stays refused)")
    void namesTheSuspendedOneOfSeveral() {
        when(hospitals.getBlockedHospitalIds()).thenReturn(Set.of(MINE_TOO));
        stored(MINE_TOO, "Clinique Test", HospitalLifecycleState.SUSPENDED, "Inspection en cours");
        HospitalContext context = HospitalContext.builder()
            .permittedHospitalIds(Set.of(MINE, MINE_TOO)).staffHospitalIds(Set.of(MINE, MINE_TOO))
            .activeHospitalId(MINE).headerOverridden(true).build();

        assertThat(gate.isBlocked(context)).as("the server rule is unchanged: one suspended blocks all").isTrue();
        assertThat(gate.noticeFor(context).facilityName()).isEqualTo("Clinique Test");
        verify(repository, never()).findLifecycleNoticeById(MINE);
    }

    @Test
    @DisplayName("someone only treated at the suspended facility is refused the same and told the general notice")
    void aPatientOfTheFacilityIsToldTheGeneralNotice() {
        when(hospitals.getBlockedHospitalIds()).thenReturn(Set.of(MINE));
        stored(MINE, "Centre Test", HospitalLifecycleState.SUSPENDED, "Contrat à renouveler");
        HospitalContext treatedThere = HospitalContext.builder().permittedHospitalIds(Set.of(MINE)).build();

        assertThat(gate.isBlocked(treatedThere)).as("the server rule is unchanged").isTrue();
        assertThat(gate.noticeFor(treatedThere)).isEqualTo(TenantBlockNotice.general());
        verify(repository, never()).findLifecycleNoticeById(MINE);
    }

    @Test
    @DisplayName("treated at one suspended facility, working at another: only the workplace is ever named")
    void onlyAWorkplaceIsNamed() {
        when(hospitals.getBlockedHospitalIds()).thenReturn(Set.of(MINE, MINE_TOO));
        stored(MINE, "Centre Test", HospitalLifecycleState.SUSPENDED, "Contrat à renouveler");
        stored(MINE_TOO, "Clinique Test", HospitalLifecycleState.SUSPENDED, "Inspection en cours");
        HospitalContext context = HospitalContext.builder()
            .permittedHospitalIds(Set.of(MINE, MINE_TOO)).staffHospitalIds(Set.of(MINE_TOO)).build();

        assertThat(gate.noticeFor(context)).isEqualTo(
            new TenantBlockNotice(TenantBlockNotice.HOSPITAL_SUSPENDED, "Clinique Test", "Inspection en cours"));
        verify(repository, never()).findLifecycleNoticeById(MINE);
    }

    @Test
    @DisplayName("a value the platform stored itself is not a sentence for the staff: the facility alone")
    void aPlatformValueIsNotShown() {
        when(hospitals.getBlockedHospitalIds()).thenReturn(Set.of(MINE));
        for (String stored : TenantBlockNotice.PLATFORM_REASONS) {
            stored(MINE, "Pharmacie Test", HospitalLifecycleState.SUSPENDED, stored);

            assertThat(gate.noticeFor(staffOf(MINE))).as(stored)
                .isEqualTo(new TenantBlockNotice(TenantBlockNotice.HOSPITAL_SUSPENDED, "Pharmacie Test", null));
        }
    }

    @Test
    @DisplayName("a reason a person typed is shown whatever its form: one word in capitals, with an underscore")
    void aTypedReasonIsShownWhateverItsForm() {
        when(hospitals.getBlockedHospitalIds()).thenReturn(Set.of(MINE));
        for (String typed : new String[] {"FRAUDE", "IMPAYE", "NON_PAIEMENT", "Audit 2026"}) {
            stored(MINE, "Centre Test", HospitalLifecycleState.SUSPENDED, typed);

            assertThat(gate.noticeFor(staffOf(MINE)).reason()).isEqualTo(typed);
        }
    }

    @Test
    @DisplayName("every value the code itself stores as a suspension reason is one of the platform's listed values")
    void everyStoredValueIsListed() throws Exception {
        java.util.regex.Pattern writer =
            java.util.regex.Pattern.compile("\\.(?:setSuspensionReason|suspensionReason)\\(\\s*([^)]*?)\\s*\\)");
        java.util.regex.Pattern constant = java.util.regex.Pattern.compile(
            "String\\s+(\\w+_REASON)\\s*=\\s*\"([^\"]*)\"");
        java.util.Map<String, String> constants = new java.util.TreeMap<>();
        java.util.List<String[]> writes = new java.util.ArrayList<>();
        java.nio.file.Path main = java.nio.file.Path.of("src/main/java");
        try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.walk(main)) {
            for (java.nio.file.Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = java.nio.file.Files.readString(file);
                java.util.regex.Matcher declared = constant.matcher(source);
                while (declared.find()) {
                    constants.put(declared.group(1), declared.group(2));
                }
                java.util.regex.Matcher written = writer.matcher(source);
                while (written.find()) {
                    writes.add(new String[] {file.getFileName().toString(), written.group(1)});
                }
            }
        }
        assertThat(writes).as("the writers of the suspension reason").hasSizeGreaterThanOrEqualTo(6);

        for (String[] write : writes) {
            String argument = write[1].substring(write[1].lastIndexOf('.') + 1);
            // What a person typed, a copy of the stored value, or nothing.
            if (argument.equals("reason") || argument.equals("null") || argument.endsWith("getSuspensionReason(")) {
                continue;
            }
            assertThat(constants).as("%s stores %s", write[0], write[1]).containsKey(argument);
            assertThat(TenantBlockNotice.PLATFORM_REASONS)
                .as("%s stores %s as a suspension reason: list its value in PLATFORM_REASONS, or the staff "
                    + "are shown an internal value", write[0], write[1])
                .contains(constants.get(argument));
        }
    }

    @Test
    @DisplayName("an archived facility, a blocked organisation, a failed read, a hand-built gate: the general notice")
    void everythingElseIsTheGeneralNotice() {
        when(hospitals.getBlockedHospitalIds()).thenReturn(Set.of(MINE, MINE_TOO));
        stored(MINE, "Centre Test", HospitalLifecycleState.ARCHIVED, "kept from an earlier suspension");
        when(repository.findLifecycleNoticeById(MINE_TOO)).thenThrow(new IllegalStateException("database away"));
        assertThat(gate.noticeFor(staffOf(MINE))).isEqualTo(TenantBlockNotice.general());
        assertThat(gate.noticeFor(staffOf(MINE_TOO))).isEqualTo(TenantBlockNotice.general());

        when(hospitals.getBlockedHospitalIds()).thenReturn(Set.of());
        when(organizations.getBlockedOrganizationIds()).thenReturn(Set.of(ORG));
        HospitalContext inBlockedOrganisation = HospitalContext.builder()
            .permittedHospitalIds(Set.of(MINE)).permittedOrganizationIds(Set.of(ORG)).build();
        assertThat(gate.isBlocked(inBlockedOrganisation)).isTrue();
        assertThat(gate.noticeFor(inBlockedOrganisation)).isEqualTo(TenantBlockNotice.general());

        when(hospitals.getBlockedHospitalIds()).thenReturn(Set.of(MINE));
        assertThat(new TenantLifecycleGate(organizations, hospitals).noticeFor(staffOf(MINE)))
            .isEqualTo(TenantBlockNotice.general());
    }

    @Test
    @DisplayName("a facility that is not blocked is never read: no name leaves for an active facility")
    void anActiveFacilityIsNeverRead() {
        when(hospitals.getBlockedHospitalIds()).thenReturn(Set.of(NOT_MINE));

        assertThat(gate.isBlocked(staffOf(MINE))).isFalse();
        assertThat(gate.noticeFor(staffOf(MINE))).isEqualTo(TenantBlockNotice.general());
        verify(repository, never()).findLifecycleNoticeById(any());
    }

    // ------------------------------------------------------------------ what the 423 says

    private static JsonNode body(TenantBlockNotice notice, Locale locale) throws Exception {
        LocaleContextHolder.setLocale(locale);
        MockHttpServletResponse response = new MockHttpServletResponse();
        HospitalScopeResponses.writeTenantBlocked(response, notice);
        assertThat(response.getStatus()).isEqualTo(423);
        assertThat(response.getHeader("X-Block-Reason")).isEqualTo("tenant-lifecycle");
        return new ObjectMapper().readTree(response.getContentAsString());
    }

    @Test
    @DisplayName("the 423 names the facility and the reason, in French, English and Spanish")
    void theRefusalSaysItInTheRequestsLanguage() throws Exception {
        TenantBlockNotice notice = TenantBlockNotice.hospitalSuspended("Centre Test", "Contrat à renouveler");

        JsonNode french = body(notice, Locale.FRENCH);
        assertThat(french.get("code").asString()).isEqualTo("HOSPITAL_SUSPENDED");
        assertThat(french.get("facilityName").asString()).isEqualTo("Centre Test");
        assertThat(french.get("reason").asString()).isEqualTo("Contrat à renouveler");
        assertThat(french.get("message").asString())
            .contains("Centre Test").contains("suspendu").contains("Contrat à renouveler");
        // Kept for the clients that already read them.
        assertThat(french.get("error").asString()).isEqualTo("tenant_blocked");
        assertThat(french.get("blockReason").asString()).isEqualTo("tenant-lifecycle");
        assertThat(french.get("status").asInt()).isEqualTo(423);

        assertThat(body(notice, Locale.ENGLISH).get("message").asString())
            .contains("Centre Test").contains("is suspended").contains("Contrat à renouveler");
        assertThat(body(notice, Locale.forLanguageTag("es")).get("message").asString())
            .contains("Centre Test").contains("suspendido").contains("Contrat à renouveler");
    }

    @Test
    @DisplayName("without a written reason the 423 has no reason; the general notice names nothing")
    void noReasonAndTheGeneralNotice() throws Exception {
        JsonNode noReason = body(TenantBlockNotice.hospitalSuspended("Centre Test", null), Locale.FRENCH);
        assertThat(noReason.has("reason")).isFalse();
        assertThat(noReason.get("message").asString()).contains("Centre Test").doesNotContain("Motif");

        for (Locale locale : new Locale[] {Locale.FRENCH, Locale.ENGLISH, Locale.forLanguageTag("es")}) {
            JsonNode general = body(TenantBlockNotice.general(), locale);
            assertThat(general.get("code").asString()).isEqualTo("TENANT_BLOCKED");
            assertThat(general.has("facilityName")).isFalse();
            assertThat(general.has("reason")).isFalse();
            assertThat(general.get("message").asString()).isNotBlank().doesNotContain("tenantLifecycle.");
        }
        assertThat(body(TenantBlockNotice.general(), Locale.FRENCH).get("message").asString())
            .isNotEqualTo(body(TenantBlockNotice.general(), Locale.ENGLISH).get("message").asString());
    }

    @Test
    @DisplayName("a name or a reason with quotes, a backslash or a line break still makes a valid body, unchanged")
    void typedTextIsEscaped() throws Exception {
        String reason = "Dossier \"A\\B\"\nsuite";
        JsonNode body = body(TenantBlockNotice.hospitalSuspended("Centre \"Test\"", reason), Locale.FRENCH);

        assertThat(body.get("facilityName").asString()).isEqualTo("Centre \"Test\"");
        assertThat(body.get("reason").asString()).isEqualTo(reason);
    }

    @Test
    @DisplayName("without a message bundle the 423 still says it, in English")
    void theEnglishDefault() throws Exception {
        MessageUtil.setMessageSource(null);

        assertThat(body(TenantBlockNotice.hospitalSuspended("Centre Test", "Audit"), Locale.FRENCH)
            .get("message").asString()).contains("Centre Test").contains("is suspended").contains("Audit");
        assertThat(body(TenantBlockNotice.general(), Locale.FRENCH).get("message").asString())
            .contains("not active");
    }
}
