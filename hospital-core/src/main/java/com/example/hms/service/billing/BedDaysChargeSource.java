package com.example.hms.service.billing;

import com.example.hms.enums.PriceListSystemKey;
import com.example.hms.enums.PriceListLinkType;
import com.example.hms.enums.ItemCategory;
import com.example.hms.model.Admission;
import com.example.hms.model.AdmissionBedStay;
import com.example.hms.model.Treatment;
import com.example.hms.repository.AdmissionBedStayRepository;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.utility.HospitalTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

/**
 * QA D972: the stay of an inpatient visit (the encounter its admission
 * opened, V193), charged by the day when the discharge closes it. Days are
 * counted as hospitals count them, by the nights spent (discharge day minus
 * admission day), and a stay that begins and ends the same day is one day.
 * Priced by the hospital's single active service named for a hospital stay,
 * else at zero for the cashier.
 *
 * <p>QA R101-04 (provisional rule): a newborn's stay
 * ({@link com.example.hms.enums.AdmissionType#NEWBORN}) is billed only the
 * days the baby held a cot of their own ({@link AdmissionBedStay}, V680): a
 * healthy newborn rooming in with the mother, with no cot, was billed two
 * hospital days. A newborn's own bed is a structured bed (a cot assigned);
 * the room typed as free text on a newborn's stay is the mother's. Every
 * other admission is billed the nights of its stay as before, whether or not
 * a bed is recorded.
 */
@Component
@RequiredArgsConstructor
@ProvisionalRule(ClinicalRuleSetKey.BED_DAYS_BY_BED_HELD)
public class BedDaysChargeSource implements VisitChargeSource {

    /** Words a hospital's priced-service name uses for a day of stay (EN/FR/ES, folded). */
    static final List<String> STAY_WORDS = List.of("hospitalisation", "hospitalization", "hospitalizacion");

    static final String BED_DAYS_CODE = "billing.checkout.bedDays";

    private final AdmissionRepository admissionRepository;
    private final AdmissionBedStayRepository bedStayRepository;

    @Override
    public BillableOrderType type() {
        return BillableOrderType.BED_DAYS;
    }

    @Override
    public List<VisitCharge> charges(Visit visit) {
        if (visit.encounter().getAdmissionId() == null) {
            return List.of();
        }
        Admission admission = admissionRepository.findById(visit.encounter().getAdmissionId()).orElse(null);
        // The stay must belong to the visit's hospital: never bill another tenant's days.
        if (admission == null || admission.getAdmissionDateTime() == null || admission.getHospital() == null
                || visit.encounter().getHospital() == null
                || !admission.getHospital().getId().equals(visit.encounter().getHospital().getId())) {
            return List.of();
        }
        LocalDate in = admission.getAdmissionDateTime().toLocalDate();
        LocalDate out;
        if (admission.getActualDischargeDateTime() != null) {
            out = admission.getActualDischargeDateTime().toLocalDate();
        } else {
            out = visit.checkedOutAt() != null ? visit.checkedOutAt().toLocalDate() : in;
        }
        // QA R101-04: a newborn is billed the nights in a cot of their own, none without one; every other
        // stay the nights of the stay, as before, bed recorded or not.
        boolean newborn = admission.getAdmissionType() == com.example.hms.enums.AdmissionType.NEWBORN;
        int days = newborn ? cotDays(admission, stayEnd(admission, visit))
            : (int) Math.max(1, ChronoUnit.DAYS.between(in, out));
        if (days == 0) {
            return List.of();
        }
        // Owner decision 2026-12-15: the bed-day line names the stay it bills (BED_DAYS + the admission's id), so
        // on the one invoice of a delivery episode it is traced to its source beside the birth line.
        java.util.UUID stayId = admission.getId();
        // PR 3: the hospital's bed-day tariff first, else its service named for a stay.
        // QA D4221 (class): a stay in observation of under 24 hours takes the hospital's observation tariff, once,
        // when its price list has one; else the bed-day tariff as before.
        boolean observation24h = admission.getAdmissionType() == com.example.hms.enums.AdmissionType.OBSERVATION
            && underADay(admission, visit);
        if (observation24h) {
            Optional<TariffResolver.Tariff> observation =
                visit.tariff(PriceListLinkType.SYSTEM, PriceListSystemKey.BED_DAY_OBSERVATION.name());
            if (observation.isPresent()) {
                return List.of(VisitCharge.tariffed(observation.get(), ItemCategory.SERVICE, 1)
                    .forOrder(stayId, null));
            }
        }
        Optional<TariffResolver.Tariff> tariff =
            visit.tariff(PriceListLinkType.SYSTEM, PriceListSystemKey.BED_DAY.name());
        if (tariff.isPresent()) {
            // QA r117 M-02: no observation tariff linked, so the ward day is taken: the line says so to the cashier.
            TariffResolver.Tariff billed = observation24h ? ConsultationTariffContext.asFallback(tariff.get()) : tariff.get();
            return List.of(VisitCharge.tariffed(billed, ItemCategory.SERVICE, days).forOrder(stayId, null));
        }
        Optional<Treatment> stay = visit.prices().naming(STAY_WORDS);
        // QA D1901: the hospital's own service name as written; else the
        // server's words, shown in each reader's language.
        if (stay.isPresent()) {
            String name = stay.get().getName();
            return List.of(VisitCharge.of(observation24h ? ConsultationTariffContext.asFallback(name) : name,
                    ItemCategory.SERVICE, days, stay)
                .forOrder(stayId, null));
        }
        return List.of(VisitCharge.worded(BillingText.of(BED_DAYS_CODE), ItemCategory.SERVICE, days, stay)
            .forOrder(stayId, null));
    }

    /**
     * The days a newborn held a cot of their own during the stay. The cot periods are joined into
     * occupancies (a move from one cot to the next, with no gap, is one occupancy); an occupancy is
     * billed its nights, and one day when it has none (a cot used for an afternoon). Dates are
     * counted once across occupancies. Zero when the baby never held a cot. A period still open
     * runs to the end of the stay.
     *
     * <p>Review of #1672: a period counts only where it overlaps the stay, by the clock and not by
     * the date (a cot recorded after the discharge, the same day, is not a day in a cot); a night
     * is a midnight of the hospital's calendar, not of the server's; and the one-day minimum is
     * per occupancy, so a cot used on Monday afternoon and again on Wednesday afternoon is two days.
     */
    private int cotDays(Admission admission, LocalDateTime stayEnd) {
        LocalDateTime stayStart = admission.getAdmissionDateTime();
        ZoneId hospitalZone = HospitalTime.zoneOf(admission.getHospital());
        java.util.Set<LocalDate> dates = new java.util.HashSet<>();
        boolean heldACot = false;
        LocalDateTime occupiedFrom = null;
        LocalDateTime occupiedTo = null;
        for (AdmissionBedStay period : bedStayRepository.findByAdmissionIdAndHospitalIdOrderByStartedAtAsc(
                admission.getId(), admission.getHospital().getId())) {
            // A newborn's own bed is a cot assigned; a typed room is the mother's.
            if (period.getStartedAt() == null || period.getBedId() == null) {
                continue;
            }
            LocalDateTime from = period.getStartedAt().isBefore(stayStart) ? stayStart : period.getStartedAt();
            LocalDateTime to = period.getEndedAt() != null ? period.getEndedAt() : stayEnd;
            if (to != null && stayEnd != null && to.isAfter(stayEnd)) {
                to = stayEnd;
            }
            if (to == null) {
                // No end of stay is known at all: the cot is held, no night can be counted.
                heldACot = true;
                continue;
            }
            if (!overlaps(from, to)) {
                continue;
            }
            heldACot = true;
            if (occupiedTo != null && !from.isAfter(occupiedTo)) {
                // Continuous with the occupancy before it (a cot-to-cot move): one occupancy.
                occupiedTo = to.isAfter(occupiedTo) ? to : occupiedTo;
                continue;
            }
            billOccupancy(dates, occupiedFrom, occupiedTo, hospitalZone);
            occupiedFrom = from;
            occupiedTo = to;
        }
        billOccupancy(dates, occupiedFrom, occupiedTo, hospitalZone);
        if (!heldACot) {
            return 0;
        }
        return Math.max(1, dates.size());
    }

    /** One occupancy's billable dates: its nights (each a date), else the day it was used. */
    private static void billOccupancy(java.util.Set<LocalDate> dates, LocalDateTime from, LocalDateTime to,
                                      ZoneId hospitalZone) {
        if (from == null || to == null) {
            return;
        }
        LocalDate first = hospitalDay(from, hospitalZone);
        LocalDate last = hospitalDay(to, hospitalZone);
        if (!first.isBefore(last)) {
            dates.add(first);
            return;
        }
        for (LocalDate night = first; night.isBefore(last); night = night.plusDays(1)) {
            dates.add(night);
        }
    }

    /** Whether the cot was held for some time inside the stay: a period that ends where it begins is none. */
    private static boolean overlaps(LocalDateTime from, LocalDateTime to) {
        return from.isBefore(to);
    }

    /** The calendar day, at the hospital, of a time the server stored on its own clock. */
    private static LocalDate hospitalDay(LocalDateTime serverTime, ZoneId hospitalZone) {
        return HospitalTime.at(serverTime, hospitalZone).toLocalDate();
    }

    /** When the stay ended: its recorded discharge, else the checkout; null when neither is known. */
    private static LocalDateTime stayEnd(Admission admission, Visit visit) {
        return admission.getActualDischargeDateTime() != null
            ? admission.getActualDischargeDateTime() : visit.checkedOutAt();
    }

    /** Whether the stay lasted under 24 hours, from the admission to the discharge (else to the checkout). */
    private static boolean underADay(Admission admission, Visit visit) {
        java.time.LocalDateTime out = admission.getActualDischargeDateTime() != null
            ? admission.getActualDischargeDateTime() : visit.checkedOutAt();
        return underADay(admission.getAdmissionDateTime(), out);
    }

    /** A stay in observation takes the observation price only under 24 hours. */
    static boolean underADay(java.time.LocalDateTime in, java.time.LocalDateTime out) {
        if (out == null || in == null) {
            return false;
        }
        // Stored times are on the server's clock: measured as instants, a clock change inside the stay counts.
        java.time.ZoneId server = java.time.ZoneId.systemDefault();
        return java.time.Duration.between(in.atZone(server).toInstant(),
            out.atZone(server).toInstant()).toHours() < 24;
    }
}
