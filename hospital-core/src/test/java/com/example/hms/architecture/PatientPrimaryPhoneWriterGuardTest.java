package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D-SMS-1 (2026-12-12): a patient's phone corrected at the desk never reached the linked sign-in account, so
 * the activation code and the reset link kept going to the old number. Class: code that writes a patient's
 * primary phone on its own. {@code PatientPrimaryPhoneService} is the one writer; each of its entry points
 * says whether the account moves, and the callers of the two that leave the account alone are listed here
 * with why. A new direct write, or a new caller of a record-only entry point, fails.
 */
@DisplayName("D-SMS-1: a patient's primary phone is written through PatientPrimaryPhoneService alone")
class PatientPrimaryPhoneWriterGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final String WRITER = "PatientPrimaryPhoneService.java";

    private static final Pattern DIRECT_WRITE = Pattern.compile("(\\w+)(?:\\.|::)setPhoneNumberPrimary\\b");
    private static final Pattern BULK_WRITE = Pattern.compile(
        "(?i)set\\s+[\\w.]*phoneNumberPrimary\\s*=|phone_number_primary\\s*=");

    /** Receivers of a {@code setPhoneNumberPrimary} that are not the patient record, by file. */
    private static final Map<String, Set<String>> NOT_THE_RECORD = Map.of(
        "NewbornRegistrationService.java", Set.of("record"),    // the registration REQUEST of a newborn
        // response DTOs masked for a reader in another organisation, never the stored record
        "ForeignOrganisationDemographics.java", Set.of("record", "lookup", "patient"),
        // the PUT and PATCH requests of a writer from another organisation (ForeignPatientWrite), never the record
        "ForeignPatientWrite.java", Set.of("sent", "kept"));

    /** Who may write the record without moving the account, and why. */
    private static final Map<String, String> RECORD_ONLY_CALLERS = Map.of(
        "PatientPortalServiceImpl.java",
        "the patient's own profile and pre-check-in: the sign-in phone moves through the verified flow",
        "PatientFhirMapper.java", "a FHIR client never moves a sign-in phone");

    /** Who creates records. */
    private static final Map<String, String> NEW_RECORD_CALLERS = Map.of(
        "PatientServiceImpl.java", "normalizePhones, on the two create paths",
        "PatientMapper.java", "toPatient");

    @Test
    void nothingWritesThePrimaryPhoneBesideTheService() throws IOException {
        Map<String, String> offenders = new TreeMap<>();
        for (Map.Entry<String, String> source : sources().entrySet()) {
            String name = source.getKey();
            if (name.equals(WRITER)) {
                continue;
            }
            Matcher write = DIRECT_WRITE.matcher(source.getValue());
            while (write.find()) {
                if (!NOT_THE_RECORD.getOrDefault(name, Set.of()).contains(write.group(1))) {
                    offenders.put(name, write.group());
                }
            }
            if (BULK_WRITE.matcher(source.getValue()).find()) {
                offenders.put(name, "a bulk update of the column");
            }
        }
        assertThat(offenders)
            .as("write a patient's primary phone through PatientPrimaryPhoneService (writeByStaff moves the "
                + "sign-in account with it)")
            .isEmpty();
    }

    @Test
    void theEntryPointsThatLeaveTheAccountAloneKeepTheirKnownCallers() throws IOException {
        assertThat(callersOf("PatientPrimaryPhoneService.writeRecordOnly("))
            .as("a new record-only writer: a staff path must use writeByStaff")
            .isEqualTo(RECORD_ONLY_CALLERS.keySet());
        assertThat(callersOf("PatientPrimaryPhoneService.onNewRecord("))
            .as("onNewRecord is for a record being created")
            .isEqualTo(NEW_RECORD_CALLERS.keySet());
    }

    @Test
    void theStaffEditsMoveTheAccountAndTheAccountEditMovesTheRecord() throws IOException {
        Map<String, String> sources = sources();
        // The PATCH (patchContacts) and the full replace (updatePatient).
        assertThat(count(sources.get("PatientServiceImpl.java"), ".writeByStaff(")).isEqualTo(2);
        // The mapper of the full replace must not write it behind the service's back.
        String mapper = sources.get("PatientMapper.java");
        String update = mapper.substring(mapper.indexOf("void updatePatientFromDto("));
        assertThat(update).doesNotContain("PhoneNumberPrimary(dto");
        // The other direction: an account's phone edited by an administrator or its verified holder.
        assertThat(sources.get("UserServiceImpl.java")).contains("primaryPhone.followAccount(user, previous)");
        // A desk edit moves a sign-in phone in one place, and only past the activation check: an activated
        // account's phone changes through its holder's own confirmation or an administrator.
        String service = sources.get("PatientPrimaryPhoneService.java");
        int check = service.indexOf("if (!awaitingActivation(account))");
        int write = service.indexOf("account.setPhoneNumber(");
        assertThat(check).as("writeByStaff refuses an activated account before it writes").isPositive();
        assertThat(write).isGreaterThan(check);
        assertThat(service.indexOf("account.setPhoneNumber(", write + 1))
            .as("one write of the account's phone in the service").isNegative();
        assertThat(service.substring(check, write)).contains("return AccountSync.ACCOUNT_ACTIVE_VERIFY_REQUIRED;");
    }

    private static Set<String> callersOf(String call) throws IOException {
        Set<String> callers = new java.util.TreeSet<>();
        for (Map.Entry<String, String> source : sources().entrySet()) {
            if (!source.getKey().equals(WRITER) && source.getValue().contains(call)) {
                callers.add(source.getKey());
            }
        }
        return callers;
    }

    private static int count(String text, String part) {
        int n = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length())) {
            n++;
        }
        return n;
    }

    private static Map<String, String> sources() throws IOException {
        Map<String, String> sources = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                // Two classes of one name in different packages are read as one text.
                sources.merge(file.getFileName().toString(), Files.readString(file), String::concat);
            }
        }
        return sources;
    }
}
