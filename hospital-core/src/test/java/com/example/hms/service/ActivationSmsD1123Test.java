package com.example.hms.service;

import com.example.hms.exception.BusinessException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.LoginAttemptService;
import com.example.hms.security.provider.FacilityAssignmentGuard;
import com.example.hms.service.support.UserAccountAccess;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D1123 (round 20): a phone-only patient could not activate from the SMS.
 * It was the fixed English string "Confirm your 'ROLE_PATIENT' role at '…'.
 * Use code: … (reference: …)" — no link, the raw role code, English for a
 * French reader — and no page took the code without the e-mail link. The
 * registrar and the hospital phone got English too, and a second SMS carried
 * the temporary password.
 *
 * <p>The SMS text is read from the REAL bundles (not a mocked source), so a
 * missing key or an untranslated sentence fails here.
 */
@ExtendWith(MockitoExtension.class)
class ActivationSmsD1123Test {

    @Mock private SmsService smsService;
    @Mock private EmailService emailService;
    @Mock private AssignmentLinkService assignmentLinkService;
    @Mock private UserRepository userRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private FacilityAssignmentGuard facilityAssignmentGuard;
    @Mock private LoginAttemptService loginAttemptService;
    @Mock private UserAccountAccess accountAccess;
    @Mock private com.example.hms.repository.StaffRepository staffRepository;
    @Mock private com.example.hms.repository.PatientRepository patientRepository;
    @Spy private MessageSource messageSource = TestMessageSources.bundles();
    @Mock private org.springframework.beans.factory.ObjectProvider<org.springframework.security.crypto.password.PasswordEncoder>
        passwordEncoderProvider;

    @InjectMocks
    private UserRoleHospitalAssignmentServiceImpl service;

    private static final String CODE = "482913";
    /** What a temporary password looks like: none may reach an SMS. */
    private static final String TEMP_PASSWORD_SHAPE = "(?=\\S*\\d)(?=\\S*[!@#$%&*])[A-Za-z0-9!@#$%&*]{14}";
    private static final java.util.regex.Pattern TEMP_PASSWORD_IN_TEXT =
        java.util.regex.Pattern.compile("(^|\\s)" + TEMP_PASSWORD_SHAPE + "(\\s|$)");
    private static final String LINK = "https://dev.e-keneya.com/onboarding/role-welcome?assignment=CHW-P-0042";

    private UserRoleHospitalAssignment assignment;
    private User patient;

    /** The refusals carry their key and resolve it through MessageUtil (#1096): give it the bundles. */
    private Object previousMessageUtilSource;

    @BeforeEach
    void setUp() {
        previousMessageUtilSource = org.springframework.test.util.ReflectionTestUtils.getField(
            com.example.hms.utility.MessageUtil.class, "messageSource");
        com.example.hms.utility.MessageUtil.setMessageSource(messageSource);
        patient = new User();
        patient.setId(UUID.randomUUID());
        patient.setUsername("70003201");
        patient.setFirstName("Assita");
        patient.setLastName("Nana");
        patient.setPhoneNumber("+22670003201");
        patient.setActive(false);
        // A new account, never used: it is owed its first password at activation.
        patient.setForcePasswordChange(true);
        patient.setPasswordHash("{bcrypt}hash-of-the-registration-password");

        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName("CHU Wend");
        hospital.setPhoneNumber("+22625000000");

        User registrar = new User();
        registrar.setId(UUID.randomUUID());
        registrar.setPhoneNumber("+22671111111");

        assignment = new UserRoleHospitalAssignment();
        assignment.setId(UUID.randomUUID());
        assignment.setAssignmentCode("CHW-P-0042");
        assignment.setConfirmationCode(CODE);
        assignment.setConfirmationSentAt(LocalDateTime.now());
        assignment.setUser(patient);
        assignment.setRole(role("ROLE_PATIENT"));
        assignment.setHospital(hospital);
        assignment.setRegisteredBy(registrar);
        assignment.setActive(false);

        lenient().when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        lenient().when(assignmentLinkService.buildProfileCompletionUrl("CHW-P-0042")).thenReturn(LINK);
        lenient().when(smsService.deliversRealSms()).thenReturn(true);
        // QA D4712: the activation SMS goes through sendTracked; these checks read every body through send.
        lenient().when(smsService.sendTracked(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString()))
            .thenAnswer(inv -> {
                smsService.send(inv.getArgument(0), inv.getArgument(1));
                return null;
            });
        lenient().when(userRepository.claimFirstPassword(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(1);
        lenient().when(userRepository.claimFirstPasswordNeverChanged(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any())).thenReturn(1);
        lenient().when(passwordEncoderProvider.getObject()).thenReturn(
            new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(4));
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
        com.example.hms.utility.MessageUtil.setMessageSource((MessageSource) previousMessageUtilSource);
    }

    private static Role role(String code) {
        Role r = new Role();
        r.setId(UUID.randomUUID());
        r.setCode(code);
        r.setName(code);
        return r;
    }

    private String smsTo(String phone) {
        ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(smsService, atLeastOnce()).send(to.capture(), body.capture());
        for (int i = 0; i < to.getAllValues().size(); i++) {
            if (phone.equals(to.getAllValues().get(i))) {
                return body.getAllValues().get(i);
            }
        }
        throw new AssertionError("no SMS to " + phone + " in " + to.getAllValues());
    }

    @ParameterizedTest(name = "{0}: the patient SMS is in the reader''s language, with the code and the link")
    @CsvSource(delimiter = '|', value = {
        "fr|activez votre compte patient à CHU Wend",
        "es|active su cuenta de paciente en CHU Wend",
        "en|activate your patient account at CHU Wend",
    })
    void thePatientCanActivateFromTheSms(String language, String sentence) {
        LocaleContextHolder.setLocale(Locale.forLanguageTag(language));

        service.sendNotifications(assignment.getId());

        String sms = smsTo("+22670003201");
        assertThat(sms).contains(sentence).contains(CODE).contains(LINK)
            .as("no raw role code").doesNotContain("ROLE_").doesNotContain("PATIENT")
            .as("no secret beyond the one-time code").doesNotContainPattern(TEMP_PASSWORD_IN_TEXT)
            .as("no emoji: they force UCS-2 and split the SMS").matches("[\\x{0000}-\\x{FFFF}]*");
        assertThat(sms.length()).as("one SMS segment for a short hospital name").isLessThanOrEqualTo(160);
    }

    @Test
    void noSmsEverCarriesTheTemporaryPassword() {
        LocaleContextHolder.setLocale(Locale.FRENCH);

        service.sendNotifications(assignment.getId());

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(smsService, atLeastOnce()).send(anyString(), body.capture());
        assertThat(body.getAllValues()).isNotEmpty()
            .noneMatch(text -> TEMP_PASSWORD_IN_TEXT.matcher(text).find());
    }

    @Test
    void theRegistrarAndHospitalCopiesAreLocalizedAndNameTheRoleByItsLabel() {
        LocaleContextHolder.setLocale(Locale.FRENCH);
        assignment.setRole(role("ROLE_NURSE"));

        service.sendNotifications(assignment.getId());

        assertThat(smsTo("+22670003201"))
            .contains("confirmez votre affectation (Infirmier(ère)) à CHU Wend").contains(CODE).contains(LINK);
        assertThat(smsTo("+22671111111")).contains("inscrit(e) comme Infirmier(ère) à CHU Wend")
            .doesNotContain("NURSE");
        assertThat(smsTo("+22625000000")).contains("nouveau compte").doesNotContain("NURSE");
    }

    @Test
    void k4_theRegistrarAndHospitalCopiesNameAPatientByFirstNameAndInitialOnly() {
        LocaleContextHolder.setLocale(Locale.FRENCH);

        service.sendNotifications(assignment.getId());

        assertThat(smsTo("+22671111111")).contains("Assita N.").doesNotContain("Nana");
        assertThat(smsTo("+22625000000")).contains("Assita N.").doesNotContain("Nana");
    }

    // ---- "I have a code": activation by phone + code, no e-mail ----

    @Test
    void thePhoneAndTheCodeActivateTheAccount() {
        when(passwordEncoderProvider.getObject()).thenReturn(
            new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(4));
        when(userRepository.findByPhoneNumber("+22670003201")).thenReturn(Optional.of(patient));
        when(assignmentRepository.findByUserId(patient.getId())).thenReturn(List.of(assignment));
        when(assignmentRepository.findByAssignmentCode("CHW-P-0042")).thenReturn(Optional.of(assignment));

        var view = service.verifyAssignmentByPhone("70 00 32 01", CODE);

        assertThat(assignment.getActive()).isTrue();
        assertThat(assignment.getConfirmationVerifiedAt()).isNotNull();
        assertThat(patient.isActive()).isTrue();
        assertThat(view.getTempPassword()).as("the sign-in details are shown once, here").matches(TEMP_PASSWORD_SHAPE);
        assertThat(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder()
            .matches(view.getTempPassword(), patient.getPasswordHash()))
            .as("the account keeps only the hash of the password shown").isTrue();
        assertThat(patient.getTemporaryPasswordExpiresAt()).as("and it expires").isNotNull();
        assertThat(patient.isForcePasswordChange()).isTrue();
    }

    @Test
    void aWrongCodeOrAnUnknownNumberAnswersTheSameAndFiveWrongCodesLockTheNumber() {
        LocaleContextHolder.setLocale(Locale.FRENCH);
        lenient().when(userRepository.findByPhoneNumber("+22670003201")).thenReturn(Optional.of(patient));
        lenient().when(assignmentRepository.findByUserId(patient.getId())).thenReturn(List.of(assignment));

        String wrong = messageOf(() -> service.verifyAssignmentByPhone("+22670003201", "000000"));
        String unknown = messageOf(() -> service.verifyAssignmentByPhone("+22679999999", CODE));
        assertThat(unknown).as("no account enumeration").isEqualTo(wrong);
        // QA D1152: the refusal is French on a French page (the key was in no bundle,
        // so the English default "Invalid confirmation code." was shown).
        assertThat(wrong).isEqualTo("Code de confirmation incorrect.");

        for (int i = 0; i < 4; i++) {
            messageOf(() -> service.verifyAssignmentByPhone("+22670003201", "000000"));
        }
        assertThatThrownBy(() -> service.verifyAssignmentByPhone("+22670003201", CODE))
            .as("the sixth try is refused even with the right code")
            .isInstanceOf(BusinessException.class)
            // QA D1152: the lock ends after its window; no "request a new code".
            .extracting("messageKey").isEqualTo("assignment.phoneActivation.tooManyAttempts");
        assertThat(assignment.getActive()).isFalse();
    }

    /**
     * QA D1275 (round 27): a child registered under a parent's number has no
     * login phone (D1061); the number is the contact on the child's patient
     * record and the code was sent to it. The code identifies the patient, so
     * the right code activates the child's account, never the parent's.
     */
    @Test
    void aPatientRegisteredUnderAnotherPersonsNumberActivatesWithTheirCode() {
        User parent = new User();
        parent.setId(UUID.randomUUID());
        parent.setPhoneNumber("+22670003201");
        UserRoleHospitalAssignment parentRole = new UserRoleHospitalAssignment();
        parentRole.setId(UUID.randomUUID());
        parentRole.setConfirmationCode("111111");
        parentRole.setUser(parent);
        parentRole.setRole(role("ROLE_PATIENT"));
        parentRole.setActive(false);
        patient.setPhoneNumber(null);
        com.example.hms.model.Patient childRecord = new com.example.hms.model.Patient();
        childRecord.setId(UUID.randomUUID());
        childRecord.setUser(patient);
        childRecord.setPhoneNumberPrimary("+226 70 00 32 01");
        when(userRepository.findByPhoneNumber("+22670003201")).thenReturn(Optional.of(parent));
        when(assignmentRepository.findByUserId(parent.getId())).thenReturn(List.of(parentRole));
        when(patientRepository.findAllByPhoneSubscriber(org.mockito.ArgumentMatchers.eq("%70003201"),
            org.mockito.ArgumentMatchers.any())).thenReturn(List.of(childRecord));
        when(assignmentRepository.findByUserId(patient.getId())).thenReturn(List.of(assignment));
        when(assignmentRepository.findByAssignmentCode("CHW-P-0042")).thenReturn(Optional.of(assignment));

        service.verifyAssignmentByPhone("70 00 32 01", CODE);

        assertThat(assignment.getActive()).isTrue();
        assertThat(patient.isActive()).isTrue();
        assertThat(parentRole.getActive()).as("the parent's account is not touched").isFalse();
    }

    @Test
    void aStaffRoleOfAPatientRecordAtTheNumberIsNotActivatedByTheContactNumber() {
        assignment.setRole(role("ROLE_NURSE"));
        patient.setPhoneNumber(null);
        com.example.hms.model.Patient patientRecord = new com.example.hms.model.Patient();
        patientRecord.setId(UUID.randomUUID());
        patientRecord.setUser(patient);
        patientRecord.setPhoneNumberPrimary("+22670003201");
        when(patientRepository.findAllByPhoneSubscriber(org.mockito.ArgumentMatchers.eq("%70003201"),
            org.mockito.ArgumentMatchers.any())).thenReturn(List.of(patientRecord));
        when(assignmentRepository.findByUserId(patient.getId())).thenReturn(List.of(assignment));

        assertThatThrownBy(() -> service.verifyAssignmentByPhone("+22670003201", CODE))
            .isInstanceOf(BusinessException.class);
        assertThat(assignment.getActive()).isFalse();
    }

    /**
     * QA D1275 (class guard): every activation entry point keyed on a phone
     * number ({@code *ByPhone} on the assignment service) also reads the
     * patient records whose contact number it is; the login holder alone
     * misses everyone registered under a shared family number.
     */
    @Test
    void everyPhoneKeyedActivationReadsThePatientContactNumbers() throws Exception {
        String impl = java.nio.file.Files.readString(java.nio.file.Path.of(
            "src/main/java/com/example/hms/service/UserRoleHospitalAssignmentServiceImpl.java"));
        List<String> byPhone = java.util.Arrays.stream(UserRoleHospitalAssignmentService.class.getMethods())
            .map(java.lang.reflect.Method::getName)
            .filter(n -> n.startsWith("verify") && n.endsWith("ByPhone"))
            .distinct().toList();
        assertThat(byPhone).isNotEmpty();
        for (String name : byPhone) {
            int at = impl.indexOf("public UserRoleAssignmentPublicViewDTO " + name + "(");
            assertThat(at).as(name).isNotNegative();
            int end = impl.indexOf("\n    }", at);
            assertThat(impl.substring(at, end)).as(name + " reads only the login holder (QA D1275)")
                .contains("patientUsersAtPhone(");
        }
    }

    private static String messageOf(Runnable call) {
        try {
            call.run();
        } catch (BusinessException e) {
            return e.getMessage();
        }
        throw new AssertionError("expected a refusal");
    }
}
