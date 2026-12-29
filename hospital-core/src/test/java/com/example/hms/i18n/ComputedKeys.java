package com.example.hms.i18n;

import com.example.hms.enums.AllergySeverity;
import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.BloodProductType;
import com.example.hms.enums.CareProgram;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.InteractionSeverity;
import com.example.hms.enums.InvoiceAdjustmentType;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.IsolationPrecautionType;
import com.example.hms.enums.ItemCategory;
import com.example.hms.enums.LabTestDefinitionApprovalStatus;
import com.example.hms.enums.LaborAlertType;
import com.example.hms.enums.LiquorColour;
import com.example.hms.enums.MedicalCertificateType;
import com.example.hms.enums.NewbornAlertType;
import com.example.hms.enums.PaymentMethod;
import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.enums.PostpartumAlertType;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.enums.RoiRequestStatus;
import com.example.hms.enums.RoutingDecisionStatus;
import com.example.hms.enums.SignatureType;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.HospitalScopeRefusedException;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.superadmin.SuperAdminPlatformRegistrySummaryDTO.AutomationStatus;
import com.example.hms.service.pharmacy.PrescriberPharmacyNotifier;
import com.example.hms.utility.NewsScoreCalculator;
import jakarta.persistence.Entity;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * QA D1536 (round 40): the inputs of every computed message key, so
 * {@link MessageKeyResolutionGuardTest} can resolve each key a computed site
 * can produce. The registry id is {@code <File>.java|<first key fragment>}, as
 * {@link MessageKeyScanner.Site#registryId()} gives it; every computed site
 * must have an entry, and every entry must still have a site.
 *
 * <p>How a domain is enumerated:
 * <ul>
 *   <li>{@link #enumValues}: every constant of the enum(s) the expression reads
 *       ({@code "cds.severity." + allergy.getSeverity().name()});</li>
 *   <li>{@link #values}: a fixed list, a static field of the class read by
 *       reflection, or the seeded role catalog;</li>
 *   <li>{@link #callers}: the literal (or same-file constant) arguments of
 *       every call of the method that builds the key; a call passing anything
 *       else fails, since its value cannot be enumerated;</li>
 *   <li>{@link #literalsIn}: every literal of a pattern in the source that
 *       produces the codes (alert codes such as {@code "labor-pph"});</li>
 *   <li>{@link #open}: an input no list can bound (a stored code, any DTO
 *       field, any enum), at a site whose lookup has a fallback by design;
 *       the reason is written beside it.</li>
 * </ul>
 */
final class ComputedKeys {

    interface Domain {
        Set<String> keys() throws IOException;
    }

    /** A site whose input no list can bound; the reason says why its lookup is safe or where its keys are checked. */
    record Open(String reason) implements Domain {
        @Override
        public Set<String> keys() {
            return Set.of();
        }
    }

    static final Map<String, Domain> REGISTRY = registry();

    private ComputedKeys() {
    }

    /**
     * Every computed and unresolved site, by its id ({@code <path>|<expression>[ #n]}), with
     * the inputs it can take. Two sites never share an id; sites built from the same inputs
     * share a domain from {@link #domains()}.
     */
    private static Map<String, Domain> registry() {
        Map<String, Domain> d = domains();
        Map<String, Domain> r = new LinkedHashMap<>();
        Domain smsReasons = () -> {
            Set<String> keys = new TreeSet<>(com.example.hms.service.integration.SmsFailureKeys.ALL);
            keys.add(com.example.hms.service.integration.SmsRecipientAllowlist.KEY_NOT_ALLOWLISTED);
            keys.addAll(List.of("phoneVerification.providerRefused", "users.recovery.smsUnavailable", "users.recovery.smsFailed"));
            return keys;
        };
        r.put("com/example/hms/mapper/LegacyBloodStockAlertText.java|PREFIX + \"product.\" + code",
            enumValues("transfusion.stock.alert.product.", BloodProductType.class));
        r.put("com/example/hms/mapper/LegacyBloodStockAlertText.java|PREFIX + \"product.\" + product",
            enumValues("transfusion.stock.alert.product.", BloodProductType.class));
        r.put("com/example/hms/mapper/LegacyBloodStockAlertText.java|PREFIX + \"rh.\" + rh",
            enumValues("transfusion.stock.alert.rh.", com.example.hms.enums.RhFactor.class));
        r.put("com/example/hms/service/scheduled/BloodStockAlertScheduler.java|\"transfusion.stock.alert.product.\" + group.getProduct()",
            enumValues("transfusion.stock.alert.product.", BloodProductType.class));
        r.put("com/example/hms/service/scheduled/BloodStockAlertScheduler.java|\"transfusion.stock.alert.product.\" + group.getProduct() #2",
            enumValues("transfusion.stock.alert.product.", BloodProductType.class));
        r.put("com/example/hms/service/scheduled/BloodStockAlertScheduler.java|\"transfusion.stock.alert.rh.\" + group.getRh()",
            enumValues("transfusion.stock.alert.rh.", com.example.hms.enums.RhFactor.class));
        r.put("com/example/hms/service/scheduled/BloodStockAlertScheduler.java|\"transfusion.stock.alert.rh.\" + group.getRh() #2",
            enumValues("transfusion.stock.alert.rh.", com.example.hms.enums.RhFactor.class));
        r.put("com/example/hms/service/PhoneVerificationServiceImpl.java|SmsFailureKeys.reason(ex, \"phoneVerification.providerRefused\")", smsReasons);
        r.put("com/example/hms/service/PhoneVerificationServiceImpl.java|SmsFailureKeys.reason(ex, \"users.recovery.smsUnavailable\")", smsReasons);
        r.put("com/example/hms/service/UserCredentialLifecycleServiceImpl.java|SmsFailureKeys.reason(ex, \"users.recovery.smsFailed\")", smsReasons);
        r.put("com/example/hms/service/UserRoleHospitalAssignmentServiceImpl.java|reason", smsReasons);
        // QA D4231 (r81): the day journal's codes in the reader's language, with the code as the fallback.
        r.put("com/example/hms/service/billing/cash/CashSessionReports.java|prefix + code",
            new Open("the journal's till, status, kind, method and operator codes go through resolveLabel, which falls"
                + " back to the code; CashSessionReportsTest.everyJournalCodeHasALabel checks every label exists"));
        // Known specialty codes have localized PDF labels; other entered text falls back unchanged.
        r.put("com/example/hms/service/pharmacy/OrdonnancePdfService.java|\"pdf.ordonnance.specialty.\" + specialization.trim()",
            enumValues("pdf.ordonnance.specialty.", com.example.hms.enums.Specialization.class));
        // V356: a provisional rule set's texts, one per ClinicalRuleSetKey.
        site(r, d, "com/example/hms/service/clinicalrules/ClinicalRuleSet.java|return TEXT_PREFIX + key.name() + \".title\"",
            "ClinicalRuleSet.java|clinicalRules.rule.title");
        r.put("com/example/hms/service/clinicalrules/HospitalRuleSignoffService.java|rule.titleKey()",
            ruleSetTexts("title"));
        // V356: a provisional rule set's texts, one per ClinicalRuleSetKey.
        site(r, d, "com/example/hms/service/clinicalrules/ClinicalRuleSet.java|return TEXT_PREFIX + key.name() + \".description\"",
            "ClinicalRuleSet.java|clinicalRules.rule.description");
        r.put("com/example/hms/service/clinicalrules/HospitalRuleSignoffService.java|rule.descriptionKey()",
            ruleSetTexts("description"));
        // V356: a provisional rule set's source.
        site(r, d, "com/example/hms/service/clinicalrules/ClinicalRuleSet.java|return TEXT_PREFIX + key.name() + \".source\"",
            "ClinicalRuleSet.java|clinicalRules.rule.source");
        r.put("com/example/hms/service/clinicalrules/HospitalRuleSignoffService.java|rule.sourceKey()",
            ruleSetTexts("source"));
        // V356: a provisional rule set's texts, one per ClinicalRuleSetKey.
        site(r, d, "com/example/hms/service/clinicalrules/ClinicalRuleSet.java|return TEXT_PREFIX + key.name() + \".approver\"",
            "ClinicalRuleSet.java|clinicalRules.rule.approver");
        r.put("com/example/hms/service/clinicalrules/HospitalRuleSignoffService.java|rule.approverKey()",
            ruleSetTexts("approver"));
        // Finding CRU1: the same text, named in the refusal of a signer account that holds no approver role.
        r.put("com/example/hms/service/clinicalrules/HospitalRuleSignoffService.java|rule.approverKey() #2",
            ruleSetTexts("approver"));
        site(r, d, "com/example/hms/cdshooks/CdsCardText.java|\"cds.severity.\" + value.name()",
            "CdsCardText.java|cds.severity.");
        site(r, d, "com/example/hms/cdshooks/CdsCardText.java|\"cds.enum.\" + value.name()",
            "CdsCardText.java|cds.enum.");
        site(r, d, "com/example/hms/cdshooks/bpa/BpaCardText.java|\"cds.bpa.\" + protocol.getProtocolCode() + \".name\"",
            "BpaCardText.java|cds.bpa.");
        site(r, d, "com/example/hms/cdshooks/bpa/BpaCardText.java|\"cds.bpa.\" + protocol.getProtocolCode() + \".summary\"",
            "BpaCardText.java|cds.bpa.");
        site(r, d, "com/example/hms/cdshooks/bpa/NewsScoreProtocolRule.java|\"cds.bpa.news2.band.\" + score.riskBand().name()",
            "NewsScoreProtocolRule.java|cds.bpa.news2.band.");
        site(r, d, "com/example/hms/cdshooks/bpa/NewsScoreProtocolRule.java|\"cds.bpa.news2.param.\" + m",
            "NewsScoreProtocolRule.java|cds.bpa.news2.param.");
        site(r, d, "com/example/hms/enums/AppointmentStatus.java|String key = \"appointment.statusLabel.\" + name()",
            "AppointmentStatus.java|appointment.statusLabel.");
        site(r, d, "com/example/hms/enums/EncounterStatus.java|String key = \"encounter.statusLabel.\" + name()",
            "EncounterStatus.java|encounter.statusLabel.");
        site(r, d, "com/example/hms/enums/InvoiceStatus.java|\"pdf.invoice.statusValue.\" + name()",
            "InvoiceStatus.java|pdf.invoice.statusValue.");
        site(r, d, "com/example/hms/enums/PrescriptionStatus.java|String key = \"cds.enum.\" + name()",
            "PrescriptionStatus.java|cds.enum.");
        site(r, d, "com/example/hms/enums/RoutingDecisionStatus.java|\"stock.routing.statusLabel.\" + name()",
            "RoutingDecisionStatus.java|stock.routing.statusLabel.");
        // The watch agents' workbook: its sheets, columns and cells.
        r.put("com/example/hms/service/watch/WatchConsoleService.java|\"watch.severity.\" + severity.name()",
            enumValues("watch.severity.", com.example.hms.enums.WatchSeverity.class));
        r.put("com/example/hms/service/watch/WatchConsoleService.java|\"watch.function.\" + finding.getFunction().name()",
            enumValues("watch.function.", com.example.hms.enums.WatchFunction.class));
        r.put("com/example/hms/service/watch/WatchConsoleService.java|\"watch.rule.\" + finding.getRule().name()",
            enumValues("watch.rule.", com.example.hms.enums.WatchRule.class));
        r.put("com/example/hms/service/watch/WatchConsoleService.java|\"watch.status.\" + finding.getStatus().name()",
            values("watch.status.", List.of("CONFIRMED", "RESOLVED")));
        r.put("com/example/hms/service/watch/WatchConsoleService.java|\"watch.column.\" + COLUMNS.get(column)",
            values("watch.column.", List.of("number", "function", "issue", "route",
                "responseCode", "reference", "occurrences", "checks", "firstSeen", "lastSeen", "status",
                "pullRequest")));
        // The size and type refusals of an upload path: one pair of keys per UploadKind.
        r.put("com/example/hms/upload/UploadAdmission.java|kind.tooLargeKey()",
            values("", java.util.Arrays.stream(com.example.hms.upload.UploadKind.values())
                .map(com.example.hms.upload.UploadKind::tooLargeKey).toList()));
        r.put("com/example/hms/upload/UploadAdmission.java|kind.unsupportedKey()",
            values("", java.util.Arrays.stream(com.example.hms.upload.UploadKind.values())
                .map(com.example.hms.upload.UploadKind::unsupportedKey).toList()));
        r.put("com/example/hms/exception/GlobalExceptionHandler.java|reason",
            new Open("an exception message passed through: a key a thrower chose, resolved if it is one, else shown as written"));
        r.put("com/example/hms/exception/GlobalExceptionHandler.java|message",
            new Open("an exception message passed through: a key a thrower chose, resolved if it is one, else shown as written"));
        r.put("com/example/hms/exception/GlobalExceptionHandler.java|message #2",
            new Open("an exception message passed through: a key a thrower chose, resolved if it is one, else shown as written"));
        site(r, d, "com/example/hms/exception/GlobalExceptionHandler.java|\"field.label.\" + leaf",
            "GlobalExceptionHandler.java|field.label.");
        site(r, d, "com/example/hms/exception/GlobalExceptionHandler.java|PARAMETER_LABEL_PREFIX + name",
            "GlobalExceptionHandler.java|field.label.param.");
        r.put("com/example/hms/exception/MfaStepUpRefusedException.java|reason.code()", mfaStepUpReasons());
        r.put("com/example/hms/exception/RequiredFields.java|(String) keyAndArgs[0]",
            new Open("the key a RequiredFields check was given; each check is a literal site at its caller"));
        r.put("com/example/hms/mapper/InBasketMapper.java|item.getTitleKey()",
            new Open("the title and body keys stored on an in-basket row; rendered with the stored text as fallback"));
        r.put("com/example/hms/mapper/InBasketMapper.java|item.getBodyKey()",
            new Open("the title and body keys stored on an in-basket row; rendered with the stored text as fallback"));
        r.put("com/example/hms/mapper/PatientMapper.java|com.example.hms.utility.PatientAddressText.display( patient.getAddress(), patient.getAddressLine1(), patient.getAddressLine2())",
            new Open("stored free text (address, allergies, history) translated only when it is a key; resolveMessage keeps it as written"));
        r.put("com/example/hms/mapper/PatientMapper.java|patient.getAllergies()",
            new Open("stored free text (address, allergies, history) translated only when it is a key; resolveMessage keeps it as written"));
        r.put("com/example/hms/mapper/PatientMapper.java|patient.getMedicalHistorySummary()",
            new Open("stored free text (address, allergies, history) translated only when it is a key; resolveMessage keeps it as written"));
        // QA R117-D-13: why a colleague cannot be the second person of a stock adjustment, one refusal per request.
        r.put("com/example/hms/service/pharmacy/StockAdjustmentSecondPerson.java|refusal",
            values("stockTransaction.secondPerson.", List.of("required", "notSelf", "invalid", "notConfirmed")));
        r.put("com/example/hms/service/pharmacy/StockAdjustmentSecondPerson.java|refusal #2",
            values("stockTransaction.secondPerson.", List.of("required", "notSelf", "invalid")));
        r.put("com/example/hms/mapper/pharmacy/PrescriptionRoutingMapper.java|entity.getReason()",
            new Open("a stored routing reason sentence; translated only when it matches a known shape"));
        r.put("com/example/hms/mapper/pharmacy/RoutingReasonText.java|legacy[1]",
            new Open("a stored routing reason sentence; translated only when it matches a known shape"));
        site(r, d, "com/example/hms/mapper/pharmacy/RoutingReasonText.java|\"stock.routing.pharmacyType.\" + type",
            "RoutingReasonText.java|stock.routing.pharmacyType.");
        site(r, d, "com/example/hms/security/tenant/ActingScopeResolver.java|String key = \"hospitalScope.refused.\" + reasonName",
            "ActingScopeResolver.java|hospitalScope.refused.");
        r.put("com/example/hms/service/CriticalValueNotificationService.java|text.key()",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        // QA r70 (C5): the same first notice, to the nurse in charge.
        r.put("com/example/hms/service/CriticalValueNotificationService.java|text.key() #2",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        // r65 D2183: the escalation text, the orderer's or the tier-2 coordinator's
        // (COORDINATOR_ESCALATION_KEY), both NotificationText.of literal sites.
        r.put("com/example/hms/service/CriticalValueNotificationService.java|sent.key()",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        site(r, d, "com/example/hms/service/EmailServiceImpl.java|\"email.role.label.\" + code",
            "EmailServiceImpl.java|email.role.label.");
        // role.notHeld names the role by its label (#1096 review), for any role a check asks for.
        r.put("com/example/hms/utility/RoleValidator.java|\"email.role.label.\" + bare",
            new Open("any role code supplied to a check, including X-Role-Code via ActingContext and PatientInsuranceServiceImpl; resolveOrNull falls back to the code when no label exists"));
        site(r, d, "com/example/hms/service/StaffInvitationNotifier.java|String roleKey = \"email.role.label.\" + bare.toUpperCase(Locale.ROOT)",
            "StaffInvitationNotifier.java|email.role.label.");
        r.put("com/example/hms/service/StaffInvitationNotifier.java|notice.roleKey()",
            new Open("the role label built by the claim just above (its own computed site); read with a fallback name"));
        r.put("com/example/hms/service/StaffInvitationNotifier.java|notice.roleKey() #2",
            new Open("the role label built by the claim just above (its own computed site); read with a fallback name"));
        r.put("com/example/hms/service/StaffInvitationNotifier.java|notice.roleKey() #3",
            new Open("the role label built by the claim just above (its own computed site); read with a fallback name"));
        r.put("com/example/hms/service/ImagingCriticalNotificationService.java|message.key()",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        // QA D4952: the escalation's notice is the step's own (cover, médecin-chef), built as message is.
        r.put("com/example/hms/service/ImagingCriticalNotificationService.java|sent.key()",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        r.put("com/example/hms/service/LabTestDefinitionServiceImpl.java|first.messageKey()",
            new Open("the first finding of the definition validator; each finding is built with a literal key"));
        site(r, d, "com/example/hms/service/LabTestDefinitionServiceImpl.java|\"lab.definition.status.\" + status.name()",
            "LabTestDefinitionServiceImpl.java|lab.definition.status.");
        site(r, d, "com/example/hms/service/LabTestDefinitionServiceImpl.java|\"lab.definition.nextAction.\" + definition.getApprovalStatus().name()",
            "LabTestDefinitionServiceImpl.java|lab.definition.nextAction.");
        site(r, d, "com/example/hms/service/MedicalCertificateServiceImpl.java|\"medicalCertificate.title.\" + certificate.type().name()",
            "MedicalCertificateServiceImpl.java|medicalCertificate.title.");
        site(r, d, "com/example/hms/service/MedicalCertificateServiceImpl.java|\"medicalCertificate.title.\" + c.type().name()",
            "MedicalCertificateServiceImpl.java|medicalCertificate.title.");
        site(r, d, "com/example/hms/service/PatientRecordPdfService.java|\"cds.severity.\" + code",
            "PatientRecordPdfService.java|cds.severity.");
        site(r, d, "com/example/hms/service/PatientRecordPdfService.java|\"cds.enum.\" + code",
            "PatientRecordPdfService.java|cds.enum.");
        site(r, d, "com/example/hms/service/PatientRecordPdfService.java|\"pdf.record.enum.\" + code",
            "PatientRecordPdfService.java|pdf.record.enum.");
        site(r, d, "com/example/hms/service/PatientServiceImpl.java|\"cds.severity.\" + (allergy.getSeverity() != null ? allergy.getSeverity().name() : LOG_UNKNOWN)",
            "PatientServiceImpl.java|cds.severity.");
        site(r, d, "com/example/hms/service/PdfInvoiceService.java|\"pdf.invoice.adjustment.\" + adjustment.getType().name()",
            "PdfInvoiceService.java|pdf.invoice.adjustment.");
        site(r, d, "com/example/hms/service/PdfInvoiceService.java|\"pdf.invoice.statusValue.\" + code",
            "PdfInvoiceService.java|pdf.invoice.statusValue.");
        site(r, d, "com/example/hms/service/PdfInvoiceService.java|\"pdf.payment.method.\" + code",
            "PdfInvoiceService.java|pdf.payment.method.");
        site(r, d, "com/example/hms/service/PdfInvoiceService.java|\"pdf.payment.operator.\" + operator",
            "PdfInvoiceService.java|pdf.payment.operator.");
        site(r, d, "com/example/hms/service/PdfInvoiceService.java|\"pdf.invoice.category.\" + category.name()",
            "PdfInvoiceService.java|pdf.invoice.category.");
        // Billing plan PR 10 (V309): the cash report names a till, a session status, a method and an operator.
        site(r, d, "com/example/hms/service/PdfInvoiceService.java|\"pdf.cash.till.\" + s.getTill()",
            "PdfInvoiceService.java|pdf.cash.till.");
        site(r, d, "com/example/hms/service/PdfInvoiceService.java|\"pdf.cash.status.\" + s.getStatus()",
            "PdfInvoiceService.java|pdf.cash.status.");
        site(r, d, "com/example/hms/service/PdfInvoiceService.java|\"pdf.payment.method.\" + safe(method)",
            "PdfInvoiceService.java|pdf.payment.method.");
        site(r, d, "com/example/hms/service/PdfInvoiceService.java|\"pdf.payment.operator.\" + o",
            "PdfInvoiceService.java|pdf.payment.operator.");
        site(r, d, "com/example/hms/service/billing/cash/CashSessionService.java|\"pdf.payment.method.\" + m",
            "PdfInvoiceService.java|pdf.payment.method.");
        site(r, d, "com/example/hms/service/billing/cash/CashSessionService.java|\"pdf.payment.operator.\" + o",
            "PdfInvoiceService.java|pdf.payment.operator.");
        site(r, d, "com/example/hms/service/PrenatalSchedulingServiceImpl.java|\"prenatal.schedule.recommendation.\" + recommendationKey(type)",
            "PrenatalSchedulingServiceImpl.java|prenatal.schedule.recommendation.");
        site(r, d, "com/example/hms/service/PrenatalSchedulingServiceImpl.java|\"prenatal.schedule.notes.\" + recommendationKey(type)",
            "PrenatalSchedulingServiceImpl.java|prenatal.schedule.notes.");
        r.put("com/example/hms/service/PrescriptionServiceImpl.java|message",
            new Open("a CDS block message already rendered by the rule that raised it; CdsCriticalBlockException shows it as written"));
        r.put("com/example/hms/service/PrescriptionServiceImpl.java|item.getBodyKey()",
            new Open("a stored in-basket title/body key; written by the order-review and transfusion writers with literal keys"));
        site(r, d, "com/example/hms/service/PrescriptionServiceImpl.java|\"cds.severity.\" + severityStr",
            "PrescriptionServiceImpl.java|cds.severity.");
        // QA D1563 / D1555: the allergy re-check's card (the allergy's severity, or UNKNOWN).
        site(r, d, "com/example/hms/service/allergy/CurrentAllergyRecheck.java|\"cds.severity.\" + (allergy.getSeverity() != null ? allergy.getSeverity().name() : \"UNKNOWN\")",
            "PrescriptionServiceImpl.java|cds.severity.");
        site(r, d, "com/example/hms/service/ResultReviewServiceImpl.java|\"signature.type.\" + type.name()",
            "ResultReviewServiceImpl.java|signature.type.");
        site(r, d, "com/example/hms/service/UserRoleHospitalAssignmentServiceImpl.java|\"users.assignment.reference.\" + entity",
            "UserRoleHospitalAssignmentServiceImpl.java|users.assignment.reference.");
        // QA r117: the registrar's and the hospital's copies, one per outcome of the person's message.
        site(r, d, "com/example/hms/service/UserRoleHospitalAssignmentServiceImpl.java|\"sms.activation.registrar\" + outcome",
            "UserRoleHospitalAssignmentServiceImpl.java|sms.activation.registrar");
        site(r, d, "com/example/hms/service/UserRoleHospitalAssignmentServiceImpl.java|\"sms.activation.registrar.platform\" + outcome",
            "UserRoleHospitalAssignmentServiceImpl.java|sms.activation.registrar.platform");
        site(r, d, "com/example/hms/service/UserRoleHospitalAssignmentServiceImpl.java|\"sms.activation.hospital\" + outcome",
            "UserRoleHospitalAssignmentServiceImpl.java|sms.activation.hospital");
        site(r, d, "com/example/hms/service/UserRoleHospitalAssignmentServiceImpl.java|\"email.role.label.\" + bare",
            "UserRoleHospitalAssignmentServiceImpl.java|email.role.label.");
        site(r, d, "com/example/hms/service/UserRoleHospitalAssignmentServiceImpl.java|\"onboarding.checklist.\" + owner + \".\" + (i + 1)",
            "UserRoleHospitalAssignmentServiceImpl.java|onboarding.checklist.");
        site(r, d, "com/example/hms/service/UserRoleHospitalAssignmentServiceImpl.java|String key = \"role.description.\" + (normalized.startsWith(ROLE_PREFIX) ? normalized : ROLE_PREFIX + normalized)",
            "UserRoleHospitalAssignmentServiceImpl.java|role.description.");
        site(r, d, "com/example/hms/service/UserServiceImpl.java|\"users.identifier.deletedAccount.\" + field",
            "UserServiceImpl.java|users.identifier.deletedAccount.");
        site(r, d, "com/example/hms/service/UserServiceImpl.java|\"users.identifier.taken.\" + field",
            "UserServiceImpl.java|users.identifier.taken.");
        site(r, d, "com/example/hms/service/billing/TransfusionChargeSource.java|return \"transfusion.productType.\" + request.getProductType().name()",
            "TransfusionChargeSource.java|transfusion.productType.");
        // QA r115: the name of an order on the cashier's list; only TransfusionChargeSource#productCodeOf gives a code.
        r.put("com/example/hms/service/billing/OrderChargeService.java|order.labelCode()",
            enumValues("transfusion.productType.", BloodProductType.class));
        // QA D2070: a taken price-list link named as the form shows it. The stored key of a SYSTEM or a
        // TRANSFUSION_PRODUCT link is a PriceListSystemKey / BloodProductType name (PriceListLinks#normalise).
        r.put("com/example/hms/service/billing/PriceListLinks.java|\"billing.priceList.systemKey.\" + storedKey",
            enumValues("billing.priceList.systemKey.", com.example.hms.enums.PriceListSystemKey.class));
        // QA D4222: the refusal of an invoice e-mail, one text per reason the message gate gives
        // (InvoiceEmailService#refusalKey, a switch with no default; InvoiceMailRefusalReasonsTest).
        r.put("com/example/hms/service/InvoiceEmailService.java|refusalKey(r)",
            values("", List.of("billing.invoice.emailOptedOut", "billing.invoice.emailUnverified")));
        r.put("com/example/hms/service/InvoiceEmailService.java|refusalKey(refused.get())",
            values("", List.of("billing.invoice.emailOptedOut", "billing.invoice.emailUnverified")));
        // Billing-money plan PR 7: a payer share that cannot take a decision names its status.
        r.put("com/example/hms/service/billing/InvoiceCoverageService.java|\"billing.payerShare.status.\" + share.getStatus().name()",
            enumValues("billing.payerShare.status.", com.example.hms.enums.PayerShareStatus.class));
        site(r, d, "com/example/hms/service/billing/PriceListLinks.java|\"transfusion.productType.\" + storedKey",
            "TransfusionChargeSource.java|transfusion.productType.");
        // QA D1901: renders a stored billing code; every code is written by a BillingText.of literal site of
        // its own (or by the V301 backfill, whose codes BillingTextRendererTest renders in FR/EN/ES), and an
        // unknown code falls back to the stored text, never a raw key.
        r.put("com/example/hms/service/billing/BillingTextRenderer.java|key",
            new Open("a stored billing text code; each is written by a BillingText.of literal site (QA D1901)"));
        r.put("com/example/hms/service/billing/BillingTextRenderer.java|key #2",
            new Open("a stored billing text code; each is written by a BillingText.of literal site (QA D1901)"));
        r.put("com/example/hms/service/credentialing/LicenseExpirySweepService.java|message.key()",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        site(r, d, "com/example/hms/service/emar/MedicationRoutes.java|\"medication.route.\" + code",
            "MedicationRoutes.java|medication.route.");
        // r81 (D4300, D4303, D4078, D4308): integration diagnostics and delivery causes.
        r.put("com/example/hms/service/integration/health/IntegrationDiagnosticText.java|key",
            new Open("a stored integration diagnostic re-read for its reader; written with the literal keys of this class"));
        r.put("com/example/hms/service/webhook/WebhookDeliveryError.java|String key = \"webhook.delivery.error.\" + name()",
            enumValues("webhook.delivery.error.", com.example.hms.service.webhook.WebhookDeliveryError.class));
        r.put("com/example/hms/service/integration/InstrumentOutboxErrorText.java|\"instrument.outbox.error.\" + cause",
            values("instrument.outbox.error.", java.util.List.of("ORDER_CANCELLED", "ORDER_ENTERED_IN_ERROR",
                "NEGATIVE_ACK", "TIMEOUT", "HOST_NOT_FOUND", "CONNECTION_REFUSED", "UNREACHABLE")));
        r.put("com/example/hms/service/impl/SuperAdminIntegrationHealthServiceImpl.java|\"integration.connector.\" + connectorId + \".displayName\"",
            values("integration.connector.", java.util.List.of("partner.nhis.displayName", "partner.nhia.displayName",
                "partner.cnamgs.displayName", "partner.mutuelle.displayName")));
        r.put("com/example/hms/service/platform/PlatformInbox.java|String nameKey = \"integration.connector.\" + integrationId + \".displayName\"",
            new Open("a connector's name when the bundle has one, else its identifier; the names are checked at the console's site"));
        r.put("com/example/hms/service/platform/PlatformInbox.java|nestedKey",
            new Open("the key argument of an inbox title, rendered for the stored fallback copy; resolved only when the bundle has it"));
        r.put("com/example/hms/service/i18n/NotificationLocalizer.java|k",
            new Open("a stored notification key re-rendered for its reader; written with literal keys"));
        r.put("com/example/hms/service/i18n/NotificationLocalizer.java|notification.getMessageKey()",
            new Open("a stored notification key re-rendered for its reader; written with literal keys"));
        r.put("com/example/hms/service/i18n/NotificationText.java|k",
            new Open("a stored notification key re-rendered for its reader; written with literal keys"));
        r.put("com/example/hms/service/i18n/NotificationText.java|key",
            new Open("a stored notification key re-rendered for its reader; written with literal keys"));
        site(r, d, "com/example/hms/service/impl/HospitalLifecycleServiceImpl.java|\"hospital.lifecycle.action.\" + action.replace(' ', '-')",
            "HospitalLifecycleServiceImpl.java|hospital.lifecycle.action.");
        site(r, d, "com/example/hms/service/impl/IsolationServiceImpl.java|\"isolation.type.\" + request.getPrecautionType().name()",
            "IsolationServiceImpl.java|isolation.type.");
        site(r, d, "com/example/hms/service/impl/LaborServiceImpl.java|\"labor.liquor.\" + entry.getLiquorColour().name()",
            "LaborServiceImpl.java|labor.liquor.");
        site(r, d, "com/example/hms/service/impl/LaborServiceImpl.java|\"labor.alert.msg.\" + code",
            "LaborServiceImpl.java|labor.alert.msg.");
        site(r, d, "com/example/hms/service/impl/LaborServiceImpl.java|\"labor.alert.type.\" + alert.getType().name()",
            "LaborServiceImpl.java|labor.alert.type.");
        // QA D4269: the refusal of a minor's own portal action; the key is one of the literals of
        // MinorPortalRights.refusalKey, and MinorPortalRightsTest resolves each in every bundle.
        r.put("com/example/hms/service/recordaccess/MinorPortalRightsGuard.java|key",
            new Open("one of the portal.minor.* literals returned by MinorPortalRights.refusalKey (messages-patient)"));
        r.put("com/example/hms/service/recordaccess/MinorPortalRightsGuard.java|key #2",
            new Open("portal.minor.noAccountUnder13, the one refusal of MinorPortalRights for ACTIVATE_ACCOUNT"));
        r.put("com/example/hms/security/context/ImpersonationLimits.java|refusalKey",
            new Open("one of the two constants ACCOUNT_CHANGE_REFUSED (messages-auth) and MONEY_WRITE_REFUSED"
                + " (messages-billing), chosen by the constructor; ImpersonationLimitsTest resolves both"));
        r.put("com/example/hms/service/impl/LaborServiceImpl.java|messageKey",
            new Open("an obstetric alert or notice key built from a registered alert code, or stored on the row"));
        site(r, d, "com/example/hms/service/impl/LaborServiceImpl.java|\"labor.alert.type.\" + alert.getType().name() #2",
            "LaborServiceImpl.java|labor.alert.type.");
        site(r, d, "com/example/hms/service/impl/LaborServiceImpl.java|String messageKey = alert.getCode() == null || alert.getMessageArgs() == null ? null : \"labor.alert.msg.\" + alert.getCode()",
            "LaborServiceImpl.java|labor.alert.msg.");
        site(r, d, "com/example/hms/service/impl/NewbornAssessmentServiceImpl.java|ALERT_MSG_PREFIX + code",
            "NewbornAssessmentServiceImpl.java|newborn.alert.msg.");
        site(r, d, "com/example/hms/service/impl/NewbornAssessmentServiceImpl.java|ALERT_MSG_PREFIX + code #2",
            "NewbornAssessmentServiceImpl.java|newborn.alert.msg.");
        site(r, d, "com/example/hms/service/impl/NewbornAssessmentServiceImpl.java|\"newborn.alert.trigger.\" + code",
            "NewbornAssessmentServiceImpl.java|newborn.alert.trigger.");
        site(r, d, "com/example/hms/service/impl/NewbornAssessmentServiceImpl.java|\"newborn.alert.type.\" + alert.getType().name()",
            "NewbornAssessmentServiceImpl.java|newborn.alert.type.");
        r.put("com/example/hms/service/impl/NewbornAssessmentServiceImpl.java|messageKey",
            new Open("an obstetric alert or notice key built from a registered alert code, or stored on the row"));
        site(r, d, "com/example/hms/service/impl/NewbornAssessmentServiceImpl.java|\"newborn.alert.type.\" + alert.getType().name() #2",
            "NewbornAssessmentServiceImpl.java|newborn.alert.type.");
        site(r, d, "com/example/hms/service/impl/NewbornAssessmentServiceImpl.java|String messageKey = alert.getCode() == null ? null : ALERT_MSG_PREFIX + alert.getCode()",
            "NewbornAssessmentServiceImpl.java|newborn.alert.msg.");
        // QA D1564: the shared vitals judgement raises NewbornAlertRules' own codes and types.
        // r54: the shared severe-blood-pressure rule's sentence, one per scope and level.
        r.put("com/example/hms/service/vitals/VitalSignJudgement.java|bloodPressure.messageKey()", severeHypertensionMessages());
        // Policy 2026-11-20 (provisional): the maternal early warning's level, alert, concern and vital-sign words.
        // Review of #1241: the level named in the obstetric pressure notice.
        r.put("com/example/hms/service/vitals/VitalSignJudgement.java|MEWS_TIER_LABEL_PREFIX + maternal.responseTier().name()",
            enumValues("cds.bpa.mews.tier.", com.example.hms.service.vitals.MaternalEarlyWarning.Tier.class));
        r.put("com/example/hms/service/vitals/VitalSignJudgement.java|MEWS_MESSAGE_PREFIX + tier.name()",
            values("vitals.alert.msg.mews.", List.of("LOW_MEDIUM", "MEDIUM", "HIGH")));
        r.put("com/example/hms/service/vitals/VitalSignJudgement.java|MATERNAL_ALERT_MESSAGE_PREFIX + alert.name()",
            values("vitals.alert.msg.maternal.", List.of("SHOCK", "SEVERE_SHOCK")));
        r.put("com/example/hms/service/vitals/MaternalEarlyWarningService.java|key",
            values("mews.escalation.", List.of("lowMedium", "medium", "high", "red")));
        r.put("com/example/hms/service/vitals/MaternalEarlyWarningService.java|ALERT_LABEL_PREFIX + a.name()",
            enumValues("mews.alert.", com.example.hms.service.vitals.MaternalEarlyWarning.HardAlert.class));
        // QA D3351: the biologist's tasks; the keys are the literals set on the item (setTitleKey / setBodyKey).
        r.put("com/example/hms/service/transfusion/PositiveAntibodyScreenService.java|titleKey",
            new Open("read back from the item: IDENTIFY_TITLE_KEY or RETROSPECTIVE_TITLE_KEY, both literal constants"));
        r.put("com/example/hms/service/transfusion/PositiveAntibodyScreenService.java|bodyKey",
            new Open("read back from the item: IDENTIFY_BODY_KEY or RETROSPECTIVE_BODY_KEY, both literal constants"));
        // V381: the notices of an incompatible release; the keys are the literals set on the item.
        r.put("com/example/hms/service/transfusion/IncompatibleReleaseNotices.java|titleKey",
            new Open("read back from the item: the COUNTERSIGN, MONITORING, HAEMOVIGILANCE and OVERDUE title keys, all literal constants"));
        r.put("com/example/hms/service/transfusion/IncompatibleReleaseNotices.java|bodyKey",
            new Open("read back from the item: the COUNTERSIGN, MONITORING, HAEMOVIGILANCE (two) and OVERDUE body keys, all literal constants"));
        // V380: the notices of an O positive release; the keys are the literals set on the item (setTitleKey / setBodyKey).
        r.put("com/example/hms/service/transfusion/OPositiveReleaseNotices.java|titleKey",
            new Open("read back from the item: the REVIEW, COUNTERSIGN, FOLLOW_UP and OVERDUE title keys, all literal constants"));
        r.put("com/example/hms/service/transfusion/OPositiveReleaseNotices.java|bodyKey",
            new Open("read back from the item: the REVIEW (four), COUNTERSIGN, FOLLOW_UP and OVERDUE body keys, all literal constants"));
        // QA D3351: what a routine issue to an allo-immunised patient still lacks (PositiveAntibodyScreenPolicy.Missing).
        r.put("com/example/hms/service/transfusion/PositiveAntibodyScreenService.java|lack.messageKey()",
            values("transfusion.antibody.", List.of("workupRequired", "antiglobulinRequired", "antigenNegativeRequired",
                "rhKellRequired", "sampleTimeRequired", "sampleInFuture", "sampleTooOld")));
        // QA D3304: the in-basket item of a medium, high or red page.
        r.put("com/example/hms/service/vitals/MaternalEarlyWarningService.java|ALERT_LABEL_PREFIX + a.name() #2",
            enumValues("mews.alert.", com.example.hms.service.vitals.MaternalEarlyWarning.HardAlert.class));
        // Offline capture: the same page, wrapped as "received late" (the wrapping key is a literal).
        r.put("com/example/hms/service/vitals/MaternalEarlyWarningService.java|key #2",
            values("mews.escalation.", List.of("lowMedium", "medium", "high", "red")));
        r.put("com/example/hms/service/escalation/UrgentAlertReading.java|key",
            values("", com.example.hms.service.escalation.UrgentAlertReading.KEYS));
        r.put("com/example/hms/service/vitals/MaternalEarlyWarningService.java|ITEM_TYPE_PREFIX + alertType",
            values("maternalWarning.alert.type.", List.of("MEWS_MEDIUM", "MEWS_HIGH", "MEWS_RED")));
        r.put("com/example/hms/service/vitals/MaternalEarlyWarningService.java|String messageKey = ITEM_MESSAGE_PREFIX + alertType",
            values("maternalWarning.alert.msg.", List.of("MEWS_MEDIUM", "MEWS_HIGH", "MEWS_RED")));
        r.put("com/example/hms/cdshooks/bpa/NewsScoreProtocolRule.java|MaternalEarlyWarningService.ALERT_LABEL_PREFIX + a.name()",
            enumValues("mews.alert.", com.example.hms.service.vitals.MaternalEarlyWarning.HardAlert.class));
        r.put("com/example/hms/cdshooks/bpa/NewsScoreProtocolRule.java|\"cds.bpa.mews.tier.\" + tier.name()",
            enumValues("cds.bpa.mews.tier.", com.example.hms.service.vitals.MaternalEarlyWarning.Tier.class));
        r.put("com/example/hms/cdshooks/bpa/NewsScoreProtocolRule.java|\"cds.bpa.mews.param.\" + m.name()",
            enumValues("cds.bpa.mews.param.", com.example.hms.service.vitals.MaternalEarlyWarning.Parameter.class));
        r.put("com/example/hms/cdshooks/bpa/NewsScoreProtocolRule.java|\"cds.bpa.mews.concern.\" + c.name()",
            enumValues("cds.bpa.mews.concern.", com.example.hms.enums.MaternalConcern.class));
        r.put("com/example/hms/service/vitals/VitalSignJudgement.java|verdict.messageKey()", severeHypertensionMessages());
        site(r, d, "com/example/hms/service/vitals/VitalSignJudgement.java|ALERT_MSG_PREFIX + f.code()",
            "NewbornAssessmentServiceImpl.java|newborn.alert.msg.");
        // QA D4105 (r81): the same code, worded with the measured value (UrgentAlertReading).
        site(r, d, "com/example/hms/service/vitals/VitalSignJudgement.java|com.example.hms.service.escalation.UrgentAlertReading.Sentence sentence = newbornReading(saved, finding).wrap(ALERT_MSG_PREFIX + finding.code(), null)",
            "NewbornAssessmentServiceImpl.java|newborn.alert.msg.");
        r.put("com/example/hms/service/vitals/VitalSignJudgement.java|sentence.key()",
            values("", List.of(com.example.hms.service.escalation.UrgentAlertReading.WITH_READING_KEY,
                com.example.hms.service.escalation.UrgentAlertReading.WITH_TIME_KEY,
                com.example.hms.service.escalation.UrgentAlertReading.WITH_READING_ON_KEY,
                com.example.hms.service.escalation.UrgentAlertReading.WITH_TIME_ON_KEY)));
        r.put("com/example/hms/service/escalation/UrgentAlertReading.java|valuesKey",
            values("", com.example.hms.service.escalation.UrgentAlertReading.KEYS));
        r.put("com/example/hms/service/escalation/UrgentAlertReading.java|valuesKey #2",
            values("", com.example.hms.service.escalation.UrgentAlertReading.KEYS));
        r.put("com/example/hms/service/escalation/UrgentAlertReading.java|valuesKey #3",
            values("", com.example.hms.service.escalation.UrgentAlertReading.KEYS));
        // QA D4102 (r81): the kind of record behind a line of the incident register.
        r.put("com/example/hms/service/escalation/UrgentAlertOverviewService.java|SOURCE_LABEL_PREFIX + source",
            values(com.example.hms.service.escalation.UrgentAlertOverviewService.SOURCE_LABEL_PREFIX,
                com.example.hms.service.escalation.UrgentAlertOverviewService.REGISTER_SOURCES));
        site(r, d, "com/example/hms/service/vitals/VitalSignJudgement.java|TYPE_PREFIX + finding.type().name()",
            "NewbornAssessmentServiceImpl.java|newborn.alert.type.");
        // QA D3862: an URGENT newborn finding on a vital set, filed for acknowledgement with its own code and type.
        site(r, d, "com/example/hms/service/vitals/VitalSignJudgement.java|String messageKey = ALERT_MSG_PREFIX + finding.code()",
            "NewbornAssessmentServiceImpl.java|newborn.alert.msg.");
        site(r, d, "com/example/hms/service/vitals/VitalSignJudgement.java|TYPE_PREFIX + finding.type().name() #2",
            "NewbornAssessmentServiceImpl.java|newborn.alert.type.");
        // QA D3862: the in-basket item of a HIGH NEWS2.
        r.put("com/example/hms/service/vitals/News2EscalationService.java|String messageKey = ITEM_MESSAGE_PREFIX + ALERT_TYPE_HIGH",
            values("news2.alert.msg.", List.of("NEWS2_HIGH")));
        // QA D3865: the severity of a known allergy printed on a prescription.
        r.put("com/example/hms/service/pharmacy/PrescriptionAllergyNotice.java|KEY_SEVERITY_PREFIX + allergy.getSeverity().name()",
            enumValues("cds.severity.", AllergySeverity.class));
        r.put("com/example/hms/service/impl/OrderReviewAfterCommit.java|notice.titleKey()",
            new Open("a stored in-basket title/body key; written by the order-review and transfusion writers with literal keys"));
        r.put("com/example/hms/service/impl/OrderReviewAfterCommit.java|notice.bodyKey()",
            new Open("a stored in-basket title/body key; written by the order-review and transfusion writers with literal keys"));
        site(r, d, "com/example/hms/service/impl/PostpartumCareServiceImpl.java|ALERT_MSG_PREFIX + code",
            "PostpartumCareServiceImpl.java|postpartum.alert.msg.");
        site(r, d, "com/example/hms/service/impl/PostpartumCareServiceImpl.java|ALERT_MSG_PREFIX + code #2",
            "PostpartumCareServiceImpl.java|postpartum.alert.msg.");
        site(r, d, "com/example/hms/service/impl/PostpartumCareServiceImpl.java|\"postpartum.alert.trigger.\" + code",
            "PostpartumCareServiceImpl.java|postpartum.alert.trigger.");
        site(r, d, "com/example/hms/service/impl/PostpartumCareServiceImpl.java|\"postpartum.alert.type.\" + alert.getType().name()",
            "PostpartumCareServiceImpl.java|postpartum.alert.type.");
        r.put("com/example/hms/service/impl/PostpartumCareServiceImpl.java|messageKey",
            new Open("an obstetric alert or notice key built from a registered alert code, or stored on the row"));
        site(r, d, "com/example/hms/service/impl/PostpartumCareServiceImpl.java|\"postpartum.alert.type.\" + alert.getType().name() #2",
            "PostpartumCareServiceImpl.java|postpartum.alert.type.");
        site(r, d, "com/example/hms/service/impl/PostpartumCareServiceImpl.java|String messageKey = alert.getCode() == null ? null : ALERT_MSG_PREFIX + alert.getCode()",
            "PostpartumCareServiceImpl.java|postpartum.alert.msg.");
        r.put("com/example/hms/service/impl/PrnMinInterval.java|refusal.key()",
            new Open("a PRN interval refusal key chosen from a fixed set in PrnMinInterval / OrderSetItemPrnRules"));
        r.put("com/example/hms/service/impl/RefillApprovalServiceImpl.java|message.key()",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        site(r, d, "com/example/hms/service/impl/SuperAdminLabOrderServiceImpl.java|\"field.label.\" + field",
            "SuperAdminLabOrderServiceImpl.java|field.label.");
        site(r, d, "com/example/hms/service/impl/SuperAdminPlatformRegistryServiceImpl.java|moduleKey + \".title\"",
            "SuperAdminPlatformRegistryServiceImpl.java|.title");
        site(r, d, "com/example/hms/service/impl/SuperAdminPlatformRegistryServiceImpl.java|moduleKey + \".description\"",
            "SuperAdminPlatformRegistryServiceImpl.java|.description");
        site(r, d, "com/example/hms/service/impl/SuperAdminPlatformRegistryServiceImpl.java|\"platform.automation.status.\" + status.name()",
            "SuperAdminPlatformRegistryServiceImpl.java|platform.automation.status.");
        r.put("com/example/hms/service/impl/TransfusionServiceImpl.java|item.getTitleKey()",
            new Open("a stored in-basket title/body key; written by the order-review and transfusion writers with literal keys"));
        r.put("com/example/hms/service/impl/TransfusionServiceImpl.java|item.getBodyKey()",
            new Open("a stored in-basket title/body key; written by the order-review and transfusion writers with literal keys"));
        site(r, d, "com/example/hms/service/impl/TransfusionServiceImpl.java|\"transfusion.productType.\" + type.name()",
            "TransfusionServiceImpl.java|transfusion.productType.");
        site(r, d, "com/example/hms/service/impl/TransfusionServiceImpl.java|\"transfusion.reactionType.\" + type.name()",
            "TransfusionServiceImpl.java|transfusion.reactionType.");
        site(r, d, "com/example/hms/service/maternity/LaborAlertArgs.java|\"labor.liquor.\" + entry.getLiquorColour().name()",
            "LaborAlertArgs.java|labor.liquor.");
        r.put("com/example/hms/service/maternity/ObstetricAlertEscalationWorker.java|alert.alertMessageKey()",
            new Open("an obstetric alert message key stored on the escalation row (labor/newborn/postpartum alert codes, registered)"));
        r.put("com/example/hms/service/maternity/ObstetricAlertEscalationWorker.java|row.getAlertMessageKey()",
            new Open("an obstetric alert message key stored on the escalation row (labor/newborn/postpartum alert codes, registered)"));
        // QA D4900 (r82): the same stored key, now also rendered on the copies a worse reading updates and in the
        // notice that tells their holders.
        // QA D4106 (r82): a step's bell held for the sweep keeps the step's own literal key (COVER_STEP_KEY,
        // LEAD_STEP_KEY, UNRESOLVED_KEY, DOCUMENTER_WAITING_KEY), every one in every language.
        r.put("com/example/hms/service/maternity/ObstetricAlertEscalationWorker.java|bell.key()",
            new Open("a step notice key held for the sweep: the worker's literal step keys (UrgentAlertNoticeWordingGuardTest)"));
        r.put("com/example/hms/service/maternity/ObstetricAlertEscalationWorker.java|first.key()",
            new Open("a step notice key held for the sweep: the worker's literal step keys (UrgentAlertNoticeWordingGuardTest)"));
        r.put("com/example/hms/service/maternity/ObstetricAlertEscalationWorker.java|row.getAlertMessageKey() #2",
            new Open("an obstetric alert message key stored on the escalation row (labor/newborn/postpartum alert codes, registered)"));
        r.put("com/example/hms/service/maternity/ObstetricAlertEscalationWorker.java|row.getAlertMessageKey() #3",
            new Open("an obstetric alert message key stored on the escalation row (labor/newborn/postpartum alert codes, registered)"));
        site(r, d, "com/example/hms/service/maternity/ObstetricAlertEscalationWorker.java|return alertType == null"
                + " || alertType.isBlank() ? null : typePrefix(sourceType) + \"type.\" + alertType",
            "ObstetricAlertEscalationWorker.java|type.");
        // QA R117: the open alerts read at the discharge, and a notice to staff, both from keys written elsewhere.
        r.put("com/example/hms/service/support/DischargeOpenAlerts.java|row.getAlertMessageKey()",
            new Open("an alert message key stored on the escalation row (labor/newborn/postpartum alert codes, registered)"));
        for (String staffNotice : List.of("notice.titleKey()", "notice.bodyKey()", "bodyKey")) {
            r.put("com/example/hms/service/support/StaffNoticeDelivery.java|" + staffNotice,
                new Open("the *_TITLE_KEY / *_BODY_KEY constant of the caller that composes the notice"
                    + " (StaffNoticeKeysTest resolves each in every bundle)"));
        }
        r.put("com/example/hms/service/support/StaffNoticeDelivery.java|key",
            new Open("a notice argument that is itself a message key, composed with the notice (StaffNoticeKeysTest)"));
        // K4: the urgent alerts that are not obstetric: their type label, and the sentence of their type.
        r.put("com/example/hms/service/escalation/UrgentAlerts.java|TYPE_PREFIX + alertType",
            values("urgentAlert.type.", com.example.hms.service.escalation.UrgentAlerts.TYPES));
        r.put("com/example/hms/service/escalation/UrgentAlerts.java|MESSAGE_PREFIX + alertType",
            values("urgentAlert.msg.", com.example.hms.service.escalation.UrgentAlerts.TYPES_WITH_OWN_SENTENCE));
        // K4: an adult's urgent hypertension filed for acknowledgement, with the sentence of its own rule.
        r.put("com/example/hms/service/vitals/VitalSignJudgement.java|bloodPressure.messageKey() #2",
            severeHypertensionMessages());
        // QA D4105 (r81): the same sentence, in the staff text that carries the measured pressure.
        r.put("com/example/hms/service/vitals/VitalSignJudgement.java|bloodPressure.messageKey() #3",
            severeHypertensionMessages());
        r.put("com/example/hms/service/maternity/ObstetricAlertText.java|keyPrefix + code",
            new Open("prefix + code: the *.alert.msg. and *.alert.trigger. keys, enumerated at the services' entries"));
        r.put("com/example/hms/service/orderset/OrderSetItemPrnRules.java|refusal.key()",
            new Open("a PRN interval refusal key chosen from a fixed set in PrnMinInterval / OrderSetItemPrnRules"));
        site(r, d, "com/example/hms/service/pharmacy/CdsCheckServiceImpl.java|\"cds.severity.\" + interaction.getSeverity().name()",
            "CdsCheckServiceImpl.java|cds.severity.");
        site(r, d, "com/example/hms/service/pharmacy/ControlledDrugRegisterService.java|\"pharmacy.register.adjustment.\" + ADJUSTMENT_CODES.get(m.group(1))",
            "ControlledDrugRegisterService.java|pharmacy.register.adjustment.");
        site(r, d, "com/example/hms/service/pharmacy/ControlledDrugRegisterService.java|\"pharmacy.register.movement.\" + type",
            "ControlledDrugRegisterService.java|pharmacy.register.movement.");
        // QA D3403 / D3415 (r70): the state of returned stock, one per ReturnedStockCondition.
        site(r, d, "com/example/hms/service/pharmacy/ControlledDrugRegisterService.java|\"pharmacy.stockCondition.\" + c.name()",
            "ControlledDrugRegisterService.java|pharmacy.stockCondition.");
        site(r, d, "com/example/hms/service/pharmacy/PharmacyClaimServiceImpl.java|\"pharmacy.claim.status.\" + target.name()",
            "PharmacyClaimServiceImpl.java|pharmacy.claim.status.");
        site(r, d, "com/example/hms/service/pharmacy/PharmacyClaimServiceImpl.java|\"pharmacy.claim.status.\" + claim.getClaimStatus().name()",
            "PharmacyClaimServiceImpl.java|pharmacy.claim.status.");
        // QA D4757 (r82): the claims CSV writes each claim's status in words.
        site(r, d, "com/example/hms/service/pharmacy/PharmacyClaimExportService.java|\"pharmacy.claim.status.\" + c.getClaimStatus().name()",
            "PharmacyClaimServiceImpl.java|pharmacy.claim.status.");
        site(r, d, "com/example/hms/service/pharmacy/PrescriberPharmacyNotificationWriter.java|KEY_PREFIX + event.name()",
            "PrescriberPharmacyNotificationWriter.java|prescription.pharmacy.event.");
        r.put("com/example/hms/service/pharmacy/PrescriberPharmacyNotificationWriter.java|text.key()",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        site(r, d, "com/example/hms/service/pharmacy/PrescriberPharmacyNotificationWriter.java|static final String PARTNER_TIMED_OUT_KEY = KEY_PREFIX + \"PARTNER_TIMED_OUT\"",
            "PrescriberPharmacyNotificationWriter.java|prescription.pharmacy.event.");
        site(r, d, "com/example/hms/service/pharmacy/PrescriberPharmacyNotificationWriter.java|static final String PARTNER_DISPENSED_WITHDRAWN_KEY = KEY_PREFIX + \"PARTNER_DISPENSED_WITHDRAWN\"",
            "PrescriberPharmacyNotificationWriter.java|prescription.pharmacy.event.");
        site(r, d, "com/example/hms/service/pharmacy/PrescriberPharmacyNotificationWriter.java|static final String DISPENSED_SUBSTITUTED_KEY = KEY_PREFIX + \"DISPENSED_SUBSTITUTED\"",
            "PrescriberPharmacyNotificationWriter.java|prescription.pharmacy.event.");
        site(r, d, "com/example/hms/service/pharmacy/PrescriberPharmacyNotificationWriter.java|static final String PARTIALLY_FILLED_SUBSTITUTED_KEY = KEY_PREFIX + \"PARTIALLY_FILLED_SUBSTITUTED\"",
            "PrescriberPharmacyNotificationWriter.java|prescription.pharmacy.event.");
        site(r, d, "com/example/hms/service/pharmacy/PrescriberPharmacyNotificationWriter.java|static final String DISPENSED_SUBSTITUTED_REASON_KEY = KEY_PREFIX + \"DISPENSED_SUBSTITUTED_REASON\"",
            "PrescriberPharmacyNotificationWriter.java|prescription.pharmacy.event.");
        site(r, d, "com/example/hms/service/pharmacy/PrescriberPharmacyNotificationWriter.java|static final String PARTIALLY_FILLED_SUBSTITUTED_REASON_KEY = KEY_PREFIX + \"PARTIALLY_FILLED_SUBSTITUTED_REASON\"",
            "PrescriberPharmacyNotificationWriter.java|prescription.pharmacy.event.");
        r.put("com/example/hms/service/pro/ProScreeningEscalationService.java|text.key()",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        r.put("com/example/hms/service/pro/ProScreeningEscalationService.java|text.key() #2",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        r.put("com/example/hms/service/pro/ProScreeningEscalationService.java|text.key() #3",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        site(r, d, "com/example/hms/service/registry/CareGapTraceService.java|\"care.gap.program.\" + enrollment.getProgram().name()",
            "CareGapTraceService.java|care.gap.program.");
        r.put("com/example/hms/service/reporting/ReportRunReason.java|key",
            new Open("a report failure key stored with the run; written from a BusinessException key"));
        site(r, d, "com/example/hms/service/roi/RoiRequestService.java|\"roi.request.status.\" + request.getStatus().name()",
            "RoiRequestService.java|roi.request.status.");
        r.put("com/example/hms/service/scheduling/PatientOutreachNotifier.java|text.key()",
            new Open("a NotificationText built by the service; each NotificationText.of / key(...) call is a literal site of its own"));
        site(r, d, "com/example/hms/service/support/DrugInteractionText.java|String key = PREFIX + (a.compareTo(b) <= 0 ? a + \".\" + b : b + \".\" + a) + \".\" + field",
            "DrugInteractionText.java|ddi.seed.");
        site(r, d, "com/example/hms/service/support/OutboundUrlGuard.java|keyPrefix + \".\" + reason",
            "OutboundUrlGuard.java|.");
        site(r, d, "com/example/hms/service/timeline/TimelineStatus.java|\"timeline.status.\" + status.getDeclaringClass().getSimpleName() + \".\" + status.name()",
            "TimelineStatus.java|timeline.status.");
        site(r, d, "com/example/hms/service/timeline/VisitTimelineRows.java|\"timeline.immunization.source.\" + code",
            "VisitTimelineRows.java|timeline.immunization.source.");
        site(r, d, "com/example/hms/service/timeline/VisitTimelineRows.java|\"timeline.status.Immunization.\" + status.trim().toUpperCase(Locale.ROOT)",
            "VisitTimelineRows.java|timeline.status.Immunization.");
        site(r, d, "com/example/hms/service/timeline/VisitTimelineRows.java|\"timeline.enum.\" + value.name()",
            "VisitTimelineRows.java|timeline.enum.");
        site(r, d, "com/example/hms/service/timeline/VisitTimelineRows.java|\"pdf.record.enum.\" + value.name()",
            "VisitTimelineRows.java|pdf.record.enum.");
        site(r, d, "com/example/hms/service/timeline/VisitTimelineRows.java|\"pdf.record.enum.\" + status.trim().toUpperCase(Locale.ROOT)",
            "VisitTimelineRows.java|pdf.record.enum.");
        site(r, d, "com/example/hms/utility/EnumQueryParam.java|\"field.label.\" + param",
            "EnumQueryParam.java|field.label.");
        // QA R115-P3-06: what a staff reader is told about a slot closed by hand (AppointmentSlotPolicy.closedSlotNotice).
        Domain closedSlotNotices = values("appointment.overbook.",
            List.of("slotClosed", "slotClosedNoReason", "slotClosedByDeactivation", "slotClosedByLeave"));
        r.put("com/example/hms/service/AppointmentServiceImpl.java|notice.messageKey()", closedSlotNotices);
        r.put("com/example/hms/service/scheduling/AppointmentSlotPolicy.java|closed.messageKey()", closedSlotNotices);
        return r;
    }

    /** Every sentence the severe-blood-pressure verdict can name: each raised scope at each level. */
    private static Domain severeHypertensionMessages() {
        return () -> {
            Set<String> keys = new TreeSet<>();
            for (com.example.hms.service.vitals.SevereHypertension.Scope scope
                    : com.example.hms.service.vitals.SevereHypertension.Scope.values()) {
                for (com.example.hms.service.vitals.SevereHypertension.Level level
                        : com.example.hms.service.vitals.SevereHypertension.Level.values()) {
                    String key = new com.example.hms.service.vitals.SevereHypertension.Verdict(scope, level).messageKey();
                    if (key != null) keys.add(key);
                }
            }
            return keys;
        };
    }

    /** {@code MessageUtil.resolve(reason.code())}: the code of every step-up refusal reason. */
    private static Domain mfaStepUpReasons() {
        return () -> {
            Set<String> keys = new TreeSet<>();
            for (com.example.hms.exception.MfaStepUpRefusedException.Reason reason
                    : com.example.hms.exception.MfaStepUpRefusedException.Reason.values()) {
                keys.add(reason.code());
            }
            return keys;
        };
    }

    /** Registers the site {@code id} with the domain {@code domain} of {@link #domains()}. */
    private static void site(Map<String, Domain> r, Map<String, Domain> d, String id, String domain) {
        Domain value = d.get(domain);
        if (value == null) {
            throw new IllegalStateException("no domain " + domain + " for " + id);
        }
        r.put(id, value);
    }

    /** The domains, by the file and the key fragment of the sites that use them. */
    private static Map<String, Domain> domains() {
        Map<String, Domain> r = new LinkedHashMap<>();

        // ---- per enum value ----------------------------------------------------------------
        for (String part : List.of("title", "description", "source", "approver")) {
            r.put("ClinicalRuleSet.java|clinicalRules.rule." + part, ruleSetTexts(part));
        }
        r.put("AppointmentStatus.java|appointment.statusLabel.", enumValues("appointment.statusLabel.", AppointmentStatus.class));
        r.put("EncounterStatus.java|encounter.statusLabel.", enumValues("encounter.statusLabel.", EncounterStatus.class));
        r.put("InvoiceStatus.java|pdf.invoice.statusValue.", enumValues("pdf.invoice.statusValue.", InvoiceStatus.class));
        r.put("PrescriptionStatus.java|cds.enum.", enumValues("cds.enum.", PrescriptionStatus.class));
        r.put("RoutingDecisionStatus.java|stock.routing.statusLabel.",
            enumValues("stock.routing.statusLabel.", RoutingDecisionStatus.class));
        r.put("CareGapTraceService.java|care.gap.program.", enumValues("care.gap.program.", CareProgram.class));
        // severityWord(InteractionSeverity | AllergySeverity); enumWord(PrescriptionStatus) and, as
        // severityWord's own fallback, the severities again.
        r.put("CdsCardText.java|cds.severity.",
            enumValues("cds.severity.", InteractionSeverity.class, AllergySeverity.class));
        r.put("CdsCardText.java|cds.enum.", enumValues("cds.enum.", PrescriptionStatus.class));
        r.put("CdsCheckServiceImpl.java|cds.severity.", enumValues("cds.severity.", InteractionSeverity.class));
        // PatientServiceImpl and PrescriptionServiceImpl: the allergy's severity, or "UNKNOWN" for none.
        r.put("PatientServiceImpl.java|cds.severity.",
            union(enumValues("cds.severity.", AllergySeverity.class), values("cds.severity.", List.of("UNKNOWN"))));
        r.put("PrescriptionServiceImpl.java|cds.severity.",
            union(enumValues("cds.severity.", AllergySeverity.class), values("cds.severity.", List.of("UNKNOWN"))));
        r.put("IsolationServiceImpl.java|isolation.type.", enumValues("isolation.type.", IsolationPrecautionType.class));
        r.put("LabTestDefinitionServiceImpl.java|lab.definition.status.",
            enumValues("lab.definition.status.", LabTestDefinitionApprovalStatus.class));
        r.put("LabTestDefinitionServiceImpl.java|lab.definition.nextAction.",
            enumValues("lab.definition.nextAction.", LabTestDefinitionApprovalStatus.class));
        r.put("LaborAlertArgs.java|labor.liquor.", enumValues("labor.liquor.", LiquorColour.class));
        r.put("LaborServiceImpl.java|labor.liquor.", enumValues("labor.liquor.", LiquorColour.class));
        r.put("LaborServiceImpl.java|labor.alert.type.", enumValues("labor.alert.type.", LaborAlertType.class));
        r.put("NewbornAssessmentServiceImpl.java|newborn.alert.type.", enumValues("newborn.alert.type.", NewbornAlertType.class));
        r.put("PostpartumCareServiceImpl.java|postpartum.alert.type.",
            enumValues("postpartum.alert.type.", PostpartumAlertType.class));
        // typePrefix(sourceType) + "type." + alertType: the obstetric sources and their type enums, the maternal
        // early warning's levels (D3304) and the adult NEWS2's high band (D3862).
        r.put("ObstetricAlertEscalationWorker.java|type.", union(
            enumValues("labor.alert.type.", LaborAlertType.class),
            enumValues("newborn.alert.type.", NewbornAlertType.class),
            enumValues("postpartum.alert.type.", PostpartumAlertType.class),
            values("maternalWarning.alert.type.", List.of("MEWS_MEDIUM", "MEWS_HIGH", "MEWS_RED")),
            values("news2.alert.type.", List.of("NEWS2_HIGH")),
            // K4: the sources that are not obstetric (UrgentAlerts.TYPES).
            values("urgentAlert.type.", com.example.hms.service.escalation.UrgentAlerts.TYPES)));
        r.put("MedicalCertificateServiceImpl.java|medicalCertificate.title.",
            enumValues("medicalCertificate.title.", MedicalCertificateType.class));
        r.put("PdfInvoiceService.java|pdf.invoice.adjustment.",
            enumValues("pdf.invoice.adjustment.", InvoiceAdjustmentType.class));
        r.put("PdfInvoiceService.java|pdf.invoice.category.", enumValues("pdf.invoice.category.", ItemCategory.class));
        r.put("PdfInvoiceService.java|pdf.invoice.statusValue.", enumValues("pdf.invoice.statusValue.", InvoiceStatus.class));
        r.put("PdfInvoiceService.java|pdf.payment.method.", enumValues("pdf.payment.method.", PaymentMethod.class));
        r.put("PdfInvoiceService.java|pdf.cash.till.",
            enumValues("pdf.cash.till.", com.example.hms.enums.CashTill.class));
        r.put("PdfInvoiceService.java|pdf.cash.status.",
            enumValues("pdf.cash.status.", com.example.hms.enums.CashSessionStatus.class));
        // Billing plan PR 9: a Mobile Money operator, or NOT_STATED for a row recorded before V308.
        r.put("PdfInvoiceService.java|pdf.payment.operator.", union(
            enumValues("pdf.payment.operator.", com.example.hms.enums.MobileMoneyOperator.class),
            values("pdf.payment.operator.", List.of("NOT_STATED"))));
        r.put("PharmacyClaimServiceImpl.java|pharmacy.claim.status.",
            enumValues("pharmacy.claim.status.", PharmacyClaimStatus.class));
        r.put("ResultReviewServiceImpl.java|signature.type.", enumValues("signature.type.", SignatureType.class));
        r.put("RoiRequestService.java|roi.request.status.", enumValues("roi.request.status.", RoiRequestStatus.class));
        r.put("SuperAdminPlatformRegistryServiceImpl.java|platform.automation.status.",
            enumValues("platform.automation.status.", AutomationStatus.class));
        r.put("TransfusionChargeSource.java|transfusion.productType.",
            enumValues("transfusion.productType.", BloodProductType.class));
        r.put("TransfusionServiceImpl.java|transfusion.productType.",
            enumValues("transfusion.productType.", BloodProductType.class));
        r.put("TransfusionServiceImpl.java|transfusion.reactionType.",
            enumValues("transfusion.reactionType.", com.example.hms.enums.TransfusionReactionType.class));
        r.put("ControlledDrugRegisterService.java|pharmacy.register.movement.",
            enumValues("pharmacy.register.movement.", StockTransactionType.class));
        r.put("ControlledDrugRegisterService.java|pharmacy.stockCondition.",
            enumValues("pharmacy.stockCondition.", com.example.hms.enums.ReturnedStockCondition.class));
        r.put("NewsScoreProtocolRule.java|cds.bpa.news2.band.",
            enumValues("cds.bpa.news2.band.", NewsScoreCalculator.RiskBand.class));
        // The reason of a HospitalScopeRefusedException: an ActingScope.Reason, GLOBAL_VIEW or PATIENT_OWNED.
        r.put("ActingScopeResolver.java|hospitalScope.refused.", union(
            enumValues("hospitalScope.refused.", actingScopeReason()),
            values("hospitalScope.refused.",
                List.of(HospitalScopeRefusedException.GLOBAL_VIEW, HospitalScopeRefusedException.PATIENT_OWNED))));
        // write(prescriptionId, event) for the events the notifier forwards, and the two partner keys.
        r.put("PrescriberPharmacyNotificationWriter.java|prescription.pharmacy.event.", union(
            () -> prefixed("prescription.pharmacy.event.",
                PrescriberPharmacyNotifier.NOTIFIED_EVENTS.stream().map(Enum::name).toList(), ""),
            values("prescription.pharmacy.event.", List.of("PARTNER_TIMED_OUT", "PARTNER_DISPENSED_WITHDRAWN",
                "DISPENSED_SUBSTITUTED", "PARTIALLY_FILLED_SUBSTITUTED", "DISPENSED_SUBSTITUTED_REASON",
                "PARTIALLY_FILLED_SUBSTITUTED_REASON"))));

        // ---- per role ----------------------------------------------------------------------
        r.put("EmailServiceImpl.java|email.role.label.", () -> prefixed("email.role.label.", bareRoleCodes(), ""));
        r.put("StaffInvitationNotifier.java|email.role.label.", () -> prefixed("email.role.label.", bareRoleCodes(), ""));
        r.put("UserRoleHospitalAssignmentServiceImpl.java|email.role.label.",
            () -> prefixed("email.role.label.", bareRoleCodes(), ""));
        // QA r117: the COPY_* suffixes sendActivationCopies chooses from ("" is the « sent » copy).
        for (String copy : List.of("sms.activation.registrar", "sms.activation.registrar.platform",
                "sms.activation.hospital")) {
            r.put("UserRoleHospitalAssignmentServiceImpl.java|" + copy,
                () -> prefixed(copy, List.of("", ".notSent", ".unconfirmed", ".byEmail"), ""));
        }
        r.put("UserRoleHospitalAssignmentServiceImpl.java|role.description.",
            () -> prefixed("role.description.", seededRoles().keySet(), ""));
        r.put("UserRoleHospitalAssignmentServiceImpl.java|onboarding.checklist.", ComputedKeys::checklistKeys);

        // ---- per field / per code: a fixed list or a static field ---------------------------
        r.put("RoutingReasonText.java|stock.routing.pharmacyType.",
            () -> prefixed("stock.routing.pharmacyType.", staticStrings(
                com.example.hms.mapper.pharmacy.RoutingReasonText.class, "PHARMACY_TYPES"), ""));
        r.put("ControlledDrugRegisterService.java|pharmacy.register.adjustment.",
            () -> prefixed("pharmacy.register.adjustment.", staticMapValues(
                com.example.hms.service.pharmacy.ControlledDrugRegisterService.class, "ADJUSTMENT_CODES"), ""));
        r.put("MedicationRoutes.java|medication.route.",
            () -> prefixed("medication.route.", staticMapValues(
                com.example.hms.service.emar.MedicationRoutes.class, "SYNONYMS"), ""));
        // recommendationKey(type): INITIAL_INTAKE, ULTRASOUND and LATE_PREGNANCY by name, every other type ROUTINE_CHECK.
        List<String> prenatal = List.of("INITIAL_INTAKE", "ULTRASOUND", "LATE_PREGNANCY", "ROUTINE_CHECK");
        r.put("PrenatalSchedulingServiceImpl.java|prenatal.schedule.recommendation.",
            values("prenatal.schedule.recommendation.", prenatal));
        r.put("PrenatalSchedulingServiceImpl.java|prenatal.schedule.notes.", values("prenatal.schedule.notes.", prenatal));
        // conflictFor(field, …): FIELD_USERNAME, FIELD_EMAIL and "phone".
        r.put("UserServiceImpl.java|users.identifier.deletedAccount.",
            callers("UserServiceImpl.java", "conflictFor", "users.identifier.deletedAccount.{0}"));
        r.put("UserServiceImpl.java|users.identifier.taken.",
            callers("UserServiceImpl.java", "conflictFor", "users.identifier.taken.{0}"));
        // Every entity with a UserRoleHospitalAssignment attribute (AssignmentReferences reads the metamodel).
        r.put("UserRoleHospitalAssignmentServiceImpl.java|users.assignment.reference.",
            () -> prefixed("users.assignment.reference.", entitiesReferencingAnAssignment(), ""));
        // The NEWS2 parameters NewsScoreCalculator reports missing.
        r.put("NewsScoreProtocolRule.java|cds.bpa.news2.param.",
            literalsIn("NewsScoreCalculator.java", "missing\\.add\\(\"(\\w+)\"\\)", "cds.bpa.news2.param.%s"));
        // The protocols with a rule in code; each has a name and a summary.
        r.put("BpaCardText.java|cds.bpa.", protocolKeys());
        r.put("PregnancyHypertensionProtocolRule.java|cds.bpa.", protocolKeys());

        // ---- the literal arguments of the callers -------------------------------------------
        r.put("HospitalLifecycleServiceImpl.java|hospital.lifecycle.action.", union(
            callers("HospitalLifecycleServiceImpl.java", "requireTransition", 2, a -> "hospital.lifecycle.action." + a.replace(' ', '-')),
            callers("HospitalLifecycleServiceImpl.java", "requireReason", 1, a -> "hospital.lifecycle.action." + a.replace(' ', '-'))));
        r.put("SuperAdminPlatformRegistryServiceImpl.java|.title",
            callers("SuperAdminPlatformRegistryServiceImpl.java", "buildModule", "{0}.title"));
        r.put("SuperAdminPlatformRegistryServiceImpl.java|.description",
            callers("SuperAdminPlatformRegistryServiceImpl.java", "buildModule", "{0}.description"));
        // fieldLabel(field) is called from requireValue(value, field) and requireBoolean(value, field).
        r.put("SuperAdminLabOrderServiceImpl.java|field.label.", union(
            callers("SuperAdminLabOrderServiceImpl.java", "requireValue", "field.label.{1}"),
            callers("SuperAdminLabOrderServiceImpl.java", "requireBoolean", "field.label.{1}")));
        r.put("EnumQueryParam.java|field.label.", callersAnywhere("EnumQueryParam\\s*\\.\\s*refusal", 0, a -> "field.label." + a));
        // refusal(field, keyPrefix, reason): the guarded URL fields' prefixes and the reasons refusal names.
        r.put("OutboundUrlGuard.java|.", () -> {
            Set<String> prefixes = new TreeSet<>();
            for (String method : List.of("requirePublicHttps", "requirePublicHttpsShape")) {
                prefixes.addAll(callersAnywhere("OutboundUrlGuard\\s*\\.\\s*" + method, 2, a -> a).keys());
            }
            Set<String> reasons = callers("OutboundUrlGuard.java", "refusal", "{2}").keys();
            Set<String> keys = new TreeSet<>();
            for (String prefix : prefixes) {
                for (String reason : reasons) {
                    keys.add(prefix + "." + reason);
                }
            }
            return keys;
        });

        // ---- alert codes: the literals of the rules that raise them ------------------------
        r.put("LaborServiceImpl.java|labor.alert.msg.",
            literalsIn("LaborServiceImpl.java", "alertText\\(\\s*\"(labor-[a-z0-9-]+)\"", "labor.alert.msg.%s"));
        Domain newbornCodes = literalsIn(List.of("NewbornAlertRules.java", "NewbornAssessmentServiceImpl.java"),
            "\"(newborn-[a-z0-9-]+)\"", "%s");
        r.put("NewbornAssessmentServiceImpl.java|newborn.alert.msg.", mapped(newbornCodes, c -> "newborn.alert.msg." + c));
        r.put("NewbornAssessmentServiceImpl.java|newborn.alert.trigger.", mapped(newbornCodes, c -> "newborn.alert.trigger." + c));
        Domain postpartumCodes = literalsIn("PostpartumCareServiceImpl.java", "alertText\\(\\s*\"(postpartum-[a-z0-9-]+)\"", "%s");
        r.put("PostpartumCareServiceImpl.java|postpartum.alert.msg.", mapped(postpartumCodes, c -> "postpartum.alert.msg." + c));
        r.put("PostpartumCareServiceImpl.java|postpartum.alert.trigger.",
            mapped(postpartumCodes, c -> "postpartum.alert.trigger." + c));

        // ---- open: no list bounds the input, and the lookup has a fallback by design --------
        r.put("GlobalExceptionHandler.java|field.label.", new Open(
            "the leaf of any request property a validation names; the lookup has a null default and the "
                + "refusal then names the property itself"));
        r.put("GlobalExceptionHandler.java|field.label.param.", new Open(
            "any query parameter a request names; the lookup has a null default and falls back to field.label"));
        r.put("DrugInteractionText.java|ddi.seed.", new Open(
            "the two RxNorm codes of a stored interaction: only seeded pairs have text, resolveOrNull keeps the "
                + "stored sentence for every other pair"));
        r.put("PatientRecordPdfService.java|cds.severity.", new Open(
            "a code stored on the record; getOrCode prints the code made readable when the bundle has none"));
        r.put("PatientRecordPdfService.java|cds.enum.", new Open(
            "any stored code of the record PDF; getOrCode falls back to the readable code"));
        r.put("PatientRecordPdfService.java|pdf.record.enum.", new Open(
            "any stored code of the record PDF; getOrCode falls back to the cds.enum word"));
        r.put("TimelineStatus.java|timeline.status.", new Open(
            "any status enum of any timeline row; resolveOrNull falls back to pdf.record.enum and the readable name"));
        r.put("VisitTimelineRows.java|timeline.enum.", new Open(
            "any enum on a timeline row; resolveOrNull falls back to pdf.record.enum and the readable name"));
        r.put("VisitTimelineRows.java|pdf.record.enum.", new Open(
            "any enum or stored status on a timeline row; resolveOrNull falls back to the readable name"));
        r.put("VisitTimelineRows.java|timeline.immunization.source.", new Open(
            "a stored immunization source; resolveOrNull falls back to the stored text"));
        r.put("VisitTimelineRows.java|timeline.status.Immunization.", new Open(
            "a stored immunization status; resolveOrNull falls back to the stored text"));
        return r;
    }

    // ---- domain builders ------------------------------------------------------------------------

    @SafeVarargs
    private static Domain enumValues(String prefix, Class<? extends Enum<?>>... enums) {
        return () -> {
            Set<String> keys = new TreeSet<>();
            for (Class<? extends Enum<?>> e : enums) {
                for (Enum<?> constant : e.getEnumConstants()) {
                    keys.add(prefix + constant.name());
                }
            }
            return keys;
        };
    }

    /** V356: clinicalRules.rule.<KEY>.<part> for every provisional rule set (ClinicalRuleSetKey). */
    private static Domain ruleSetTexts(String part) {
        return () -> {
            Set<String> keys = new TreeSet<>();
            for (com.example.hms.service.clinicalrules.ClinicalRuleSetKey key
                    : com.example.hms.service.clinicalrules.ClinicalRuleSetKey.values()) {
                keys.add("clinicalRules.rule." + key.name() + "." + part);
            }
            return keys;
        };
    }

    private static Domain values(String prefix, Collection<String> values) {
        return () -> prefixed(prefix, values, "");
    }

    private static Domain union(Domain... domains) {
        return () -> {
            Set<String> keys = new TreeSet<>();
            for (Domain d : domains) {
                keys.addAll(d.keys());
            }
            return keys;
        };
    }

    private static Domain mapped(Domain domain, UnaryOperator<String> toKey) {
        return () -> {
            Set<String> keys = new TreeSet<>();
            for (String value : domain.keys()) {
                keys.add(toKey.apply(value));
            }
            return keys;
        };
    }

    private static Set<String> prefixed(String prefix, Collection<String> values, String suffix) {
        Set<String> keys = new TreeSet<>();
        for (String v : values) {
            keys.add(prefix + v + suffix);
        }
        return keys;
    }

    /**
     * The keys built from every call of {@code method} in {@code file}: {@code template}'s
     * {@code {i}} is the call's i-th argument. A call whose used arguments are not literals
     * (or same-file constants) cannot be enumerated, and fails.
     */
    private static Domain callers(String file, String method, String template) {
        return () -> {
            Set<String> keys = new TreeSet<>();
            List<List<String>> calls = MessageKeyScanner.literalCallArguments(source(file), method);
            if (calls.isEmpty()) {
                throw new IllegalStateException(file + " has no call of " + method + " any more");
            }
            Matcher placeholder = Pattern.compile("\\{(\\d+)}").matcher(template);
            List<Integer> used = new ArrayList<>();
            while (placeholder.find()) {
                used.add(Integer.parseInt(placeholder.group(1)));
            }
            for (List<String> args : calls) {
                String key = template;
                for (int i : used) {
                    String value = i < args.size() ? args.get(i) : null;
                    if (value == null) {
                        throw new IllegalStateException(file + ": a call of " + method + " passes argument " + i
                            + " that is not a literal or a constant, so the keys it builds cannot be enumerated: "
                            + "register its domain another way");
                    }
                    key = key.replace("{" + i + "}", value);
                }
                keys.add(key);
            }
            return keys;
        };
    }

    private static Domain callers(String file, String method, int index, UnaryOperator<String> toKey) {
        return () -> {
            Set<String> keys = new TreeSet<>();
            for (String key : callers(file, method, "{" + index + "}").keys()) {
                keys.add(toKey.apply(key));
            }
            return keys;
        };
    }

    /** Like {@link #callers}, for a static method called from any file ({@code qualifiedCall} is a regex). */
    private static Domain callersAnywhere(String qualifiedCall, int index, UnaryOperator<String> toKey) {
        return () -> {
            Set<String> keys = new TreeSet<>();
            Pattern call = Pattern.compile(qualifiedCall + "\\s*\\(");
            for (Map.Entry<String, String> file : sources().entrySet()) {
                String src = MessageKeyScanner.stripComments(file.getValue());
                Matcher m = call.matcher(src);
                while (m.find()) {
                    int close = MessageBundleParityTest.matchingParen(src, m.end());
                    List<String> args = MessageBundleParityTest.topLevelArguments(src.substring(m.end(), close));
                    String arg = index < args.size() ? args.get(index).trim() : "";
                    if (!(arg.startsWith("\"") && arg.endsWith("\""))) {
                        throw new IllegalStateException(file.getKey() + ": " + qualifiedCall + " is called with "
                            + arg + ", which is not a literal: register its domain another way");
                    }
                    keys.add(toKey.apply(arg.substring(1, arg.length() - 1)));
                }
            }
            if (keys.isEmpty()) {
                throw new IllegalStateException("no call of " + qualifiedCall + " any more");
            }
            return keys;
        };
    }

    private static Domain literalsIn(String file, String regex, String format) {
        return literalsIn(List.of(file), regex, format);
    }

    private static Domain literalsIn(List<String> files, String regex, String format) {
        return () -> {
            Set<String> keys = new TreeSet<>();
            Pattern p = Pattern.compile(regex);
            for (String file : files) {
                Matcher m = p.matcher(MessageKeyScanner.stripComments(source(file)));
                while (m.find()) {
                    keys.add(String.format(Locale.ROOT, format, m.group(1)));
                }
            }
            return keys;
        };
    }

    /** {@code cds.bpa.<code>.name} and {@code .summary} for every protocol rule's PROTOCOL_CODE. */
    private static Domain protocolKeys() {
        return () -> {
            Set<String> keys = new TreeSet<>();
            Pattern code = Pattern.compile("PROTOCOL_CODE\\s*=\\s*\"(\\w+)\"");
            for (Map.Entry<String, String> file : sources().entrySet()) {
                if (!file.getKey().endsWith("ProtocolRule.java")) {
                    continue;
                }
                Matcher m = code.matcher(file.getValue());
                while (m.find()) {
                    keys.add("cds.bpa." + m.group(1) + ".name");
                    keys.add("cds.bpa." + m.group(1) + ".summary");
                }
            }
            if (keys.isEmpty()) {
                throw new IllegalStateException("no BPA protocol rule found");
            }
            return keys;
        };
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends Enum<?>> actingScopeReason() {
        try {
            return (Class<? extends Enum<?>>) Class.forName("com.example.hms.security.tenant.ActingScope$Reason");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, String> seededRoles() {
        return (Map<String, String>) ReflectionTestUtils.invokeMethod(
            com.example.hms.seed.RoleSeeder.class, "buildRoleCatalog");
    }

    private static List<String> bareRoleCodes() {
        return seededRoles().keySet().stream()
            .map(code -> code.startsWith("ROLE_") ? code.substring("ROLE_".length()) : code)
            .toList();
    }

    @SuppressWarnings("unchecked")
    private static Set<String> checklistKeys() {
        Map<String, List<String>> all = new LinkedHashMap<>((Map<String, List<String>>) ReflectionTestUtils.getField(
            com.example.hms.service.UserRoleHospitalAssignmentServiceImpl.class, "ROLE_PROFILE_CHECKLISTS"));
        all.put((String) ReflectionTestUtils.getField(
                com.example.hms.service.UserRoleHospitalAssignmentServiceImpl.class, "DEFAULT_CHECKLIST_KEY"),
            (List<String>) ReflectionTestUtils.getField(
                com.example.hms.service.UserRoleHospitalAssignmentServiceImpl.class, "DEFAULT_PROFILE_CHECKLIST"));
        Set<String> keys = new TreeSet<>();
        all.forEach((owner, lines) -> {
            for (int i = 1; i <= lines.size(); i++) {
                keys.add("onboarding.checklist." + owner + "." + i);
            }
        });
        return keys;
    }

    @SuppressWarnings("unchecked")
    private static Collection<String> staticStrings(Class<?> type, String field) {
        return (Collection<String>) ReflectionTestUtils.getField(type, field);
    }

    @SuppressWarnings("unchecked")
    private static Collection<String> staticMapValues(Class<?> type, String field) {
        return new LinkedHashSet<>(((Map<String, String>) ReflectionTestUtils.getField(type, field)).values());
    }

    /** The simple names of every entity with an attribute of type UserRoleHospitalAssignment. */
    private static Set<String> entitiesReferencingAnAssignment() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
        Set<String> names = new TreeSet<>();
        for (BeanDefinition candidate : scanner.findCandidateComponents("com.example.hms")) {
            try {
                Class<?> type = Class.forName(candidate.getBeanClassName());
                if (type == UserRoleHospitalAssignment.class
                        || type == com.example.hms.model.AuditEventLog.class) {
                    continue;
                }
                for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                    if (Arrays.stream(c.getDeclaredFields()).map(Field::getType)
                            .anyMatch(t -> t == UserRoleHospitalAssignment.class)) {
                        names.add(type.getSimpleName());
                        break;
                    }
                }
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }
        return names;
    }

    // ---- sources ------------------------------------------------------------------------------

    private static Map<String, String> sources;

    private static synchronized Map<String, String> sources() throws IOException {
        if (sources == null) {
            // By path under src/main/java, as the scanner keys them: two classes with one simple
            // name are both kept.
            sources = MessageKeyScanner.mainSources();
        }
        return sources;
    }

    /** The source of {@code file}: a path, or a simple file name that exactly one path ends with. */
    private static String source(String file) throws IOException {
        if (sources().containsKey(file)) {
            return sources().get(file);
        }
        List<String> matches = sources().keySet().stream().filter(p -> p.endsWith("/" + file)).toList();
        if (matches.size() != 1) {
            throw new IllegalStateException(matches.isEmpty() ? "no source file " + file
                : file + " names several sources, give its path: " + matches);
        }
        return sources().get(matches.get(0));
    }
}
