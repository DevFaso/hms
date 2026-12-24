package com.example.hms.service.pharmacy;

import com.example.hms.cdshooks.rules.CdsRuleEngine;
import com.example.hms.cdshooks.rules.DrugDrugInteractionRule;
import com.example.hms.cdshooks.rules.OtherHospitalOrders;
import com.example.hms.enums.CdsAlertSeverity;
import com.example.hms.enums.InteractionSeverity;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.DrugInteraction;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.payload.dto.pharmacy.CdsAlertResult;
import com.example.hms.persistence.JpaProxyUtils;
import com.example.hms.repository.DrugInteractionRepository;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * P-08: Prospective CDS at dispense time.
 *
 * <p>Two checks are performed:
 * <ol>
 *   <li><b>Drug-drug interaction</b> — looks up known interactions between the
 *       prescription's drug and every order the patient is on, this hospital's and
 *       those of the other hospitals the caller may read (QA R117-J-09), each drug by
 *       its code or its name ({@link InteractingDrug}, QA R117-D-01).
 *       The highest {@link InteractionSeverity} found drives the alert level.</li>
 *   <li><b>Therapeutic overlap</b> — flags WARNING when the patient already has
 *       an active prescription for the exact same drug code (likely double-dose).</li>
 * </ol>
 *
 * <p>The retrospective timeline view in {@code MedicationHistoryServiceImpl}
 * still produces the same kinds of findings — that retains its value for chart
 * review, but no longer needs to be the only line of defence.
 */
@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class CdsCheckServiceImpl implements CdsCheckService {

    private static final Set<PrescriptionStatus> ACTIVE_STATUSES = Set.of(
            PrescriptionStatus.SIGNED,
            PrescriptionStatus.TRANSMITTED,
            PrescriptionStatus.PARTIALLY_FILLED,
            PrescriptionStatus.DISPENSED
    );

    private final DrugInteractionRepository drugInteractionRepository;
    private final PrescriptionRepository prescriptionRepository;
    private final RoleValidator roleValidator;
    private final MedicationCatalogItemRepository catalogRepository;

    /** Absent when built outside Spring, and only this hospital's orders are then read. */
    private OtherHospitalOrders otherHospitalOrders;

    @Autowired(required = false)
    public void setOtherHospitalOrders(OtherHospitalOrders otherHospitalOrders) {
        this.otherHospitalOrders = otherHospitalOrders;
    }

    @Override
    public CdsAlertResult checkAtDispense(Prescription prescription, UUID patientId) {
        if (prescription == null || patientId == null) {
            return CdsAlertResult.clear();
        }

        UUID hospitalId = prescription.getHospital() != null
                ? prescription.getHospital().getId()
                : roleValidator.requireActiveHospitalId();

        List<DrugInteraction> known = drugInteractionRepository.findByActiveTrue();
        InteractingDrug dispensed = drugsOf(List.of(prescription), hospitalId).get(0);
        if (!dispensed.isIdentified(known)) {
            // Cannot evaluate a medicine nothing identifies; surface as INFO so the
            // pharmacist is aware their software has no prospective check in this case.
            log.debug("Skipping CDS for prescription {} — medicine not identified", prescription.getId());
            return new CdsAlertResult(
                    CdsAlertSeverity.INFO,
                    // QA D1102 class: the pharmacist's language, never a French literal.
                    List.of(MessageUtil.resolveOrRaw("pharmacy.cds.noCode")),
                    false
            );
        }

        // The patient's orders at this hospital (excluding the one being dispensed).
        List<Prescription> orders = prescriptionRepository
                .findByPatient_IdAndHospital_Id(patientId, hospitalId).stream()
                .filter(p -> p.getId() == null || !p.getId().equals(prescription.getId()))
                .toList();

        String prescribedCode = normalize(prescription.getMedicationCode());
        Set<String> activeCodes = new HashSet<>();
        for (Prescription p : orders) {
            if (p.getStatus() != null && ACTIVE_STATUSES.contains(p.getStatus())) {
                activeCodes.add(normalize(p.getMedicationCode()));
            }
        }

        List<String> alerts = new ArrayList<>();
        CdsAlertSeverity worst = CdsAlertSeverity.NONE;

        // Therapeutic overlap (same drug code already active).
        if (prescribedCode != null && activeCodes.contains(prescribedCode)) {
            alerts.add(MessageUtil.resolveOrRaw("pharmacy.cds.overlap",
                    prescription.getMedicationName()));
            worst = escalate(worst, CdsAlertSeverity.WARNING);
        }

        // Drug-drug interactions.
        for (Named named : interactions(dispensed, orders, hospitalId, patientId, known)) {
            alerts.add(formatInteractionAlert(named.interaction(), named.elsewhere()));
            worst = escalate(worst, mapSeverity(named.interaction().getSeverity()));
        }

        boolean requiresOverride = worst == CdsAlertSeverity.CRITICAL;
        if (worst != CdsAlertSeverity.NONE) {
            log.info("CDS alert (severity={}) for prescription {} of patient {}",
                    worst, prescription.getId(), patientId);
        }
        return new CdsAlertResult(worst, List.copyOf(alerts), requiresOverride);
    }

    /** An interaction, and the name of the other hospital whose order it is with; {@code null} for this one's. */
    private record Named(DrugInteraction interaction, String elsewhere) {
    }

    /** Each interaction once, named with this hospital's order when both hospitals wrote one. */
    private List<Named> interactions(InteractingDrug dispensed, List<Prescription> orders, UUID hospitalId,
                                     UUID patientId, List<DrugInteraction> known) {
        Map<Set<Set<String>>, Named> found = new LinkedHashMap<>();
        List<Prescription> running = orders.stream()
                .filter(CdsRuleEngine::inForce)
                .filter(order -> !DrugDrugInteractionRule.isLongOver(order))
                .toList();
        for (InteractingDrug other : drugsOf(running, hospitalId)) {
            for (DrugInteraction row : dispensed.interactionsWith(other, known)) {
                found.merge(InteractingDrug.pairOf(row), new Named(row, null),
                        (a, b) -> new Named(InteractingDrug.moreSevere(a.interaction(), b.interaction()), null));
            }
        }
        List<Prescription> shown = new ArrayList<>();
        for (Prescription order : ordersElsewhere(patientId, hospitalId)) {
            InteractingDrug other = drugsOf(List.of(order), JpaProxyUtils.idOf(order.getHospital())).get(0);
            for (DrugInteraction row : dispensed.interactionsWith(other, known)) {
                if (found.putIfAbsent(InteractingDrug.pairOf(row), new Named(row, order.getHospital().getName())) == null) {
                    shown.add(order);
                }
            }
        }
        if (!shown.isEmpty()) {
            otherHospitalOrders.recordShown(patientId, hospitalId, shown);
        }
        return new ArrayList<>(found.values());
    }

    private List<Prescription> ordersElsewhere(UUID patientId, UUID hospitalId) {
        return otherHospitalOrders == null ? List.of() : otherHospitalOrders.read(patientId, hospitalId);
    }

    private List<InteractingDrug> drugsOf(List<Prescription> orders, UUID hospitalId) {
        List<MedicationCatalogItem> items = InteractingDrug.itemsOf(orders, hospitalId, catalogRepository);
        List<InteractingDrug> drugs = new ArrayList<>(orders.size());
        for (int i = 0; i < orders.size(); i++) {
            drugs.add(InteractingDrug.of(orders.get(i).getMedicationName(), orders.get(i).getMedicationCode(), items.get(i), null));
        }
        return drugs;
    }

    /** Normalises drug codes so case / whitespace differences don't break matches. */
    private static String normalize(String code) {
        if (code == null) return null;
        String trimmed = code.trim();
        return trimmed.isEmpty() ? null : trimmed.toUpperCase();
    }

    private static String formatInteractionAlert(DrugInteraction interaction, String elsewhere) {
        // QA D887: the seeded description in the pharmacist's language.
        String localized = com.example.hms.service.support.DrugInteractionText.localized(
                interaction.getDrug1Code(), interaction.getDrug2Code(), "description",
                interaction.getDescription());
        String desc = localized != null && !localized.isBlank()
                ? localized
                : com.example.hms.utility.MessageUtil.resolveOrRaw("pharmacy.cds.interactionDefault");
        // QA D1102 class: the severity in words, never the enum code. QA D1134:
        // the interaction's (feminine) form, "majeure", not the masculine "majeur".
        String severity = interaction.getSeverity() == null ? ""
                : com.example.hms.utility.MessageUtil.resolveOrRaw("cds.severity." + interaction.getSeverity().name());
        String alert = MessageUtil.resolveOrRaw("pharmacy.cds.interaction",
                severity,
                interaction.getDrug1Name(),
                interaction.getDrug2Name(),
                desc);
        return elsewhere == null ? alert : alert + " " + MessageUtil.resolveOrRaw("cds.otherHospital", elsewhere);
    }

    private static CdsAlertSeverity mapSeverity(InteractionSeverity sev) {
        if (sev == null) return CdsAlertSeverity.INFO;
        return switch (sev) {
            case CONTRAINDICATED, MAJOR -> CdsAlertSeverity.CRITICAL;
            case MODERATE -> CdsAlertSeverity.WARNING;
            case MINOR, UNKNOWN -> CdsAlertSeverity.INFO;
        };
    }

    private static CdsAlertSeverity escalate(CdsAlertSeverity current, CdsAlertSeverity candidate) {
        return current.ordinal() >= candidate.ordinal() ? current : candidate;
    }
}
