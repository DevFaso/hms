package com.example.hms.service.billing;

import com.example.hms.enums.EncounterType;
import com.example.hms.model.Appointment;
import com.example.hms.model.Encounter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

public final class CheckInTariff {
    private CheckInTariff() {}

    public static Encounter checkInVisit(Appointment appointment, String reason, LocalDateTime arrival) {
        Encounter visit = new Encounter();
        visit.setEncounterType(EncounterType.CONSULTATION);
        visit.setAppointment(appointment);
        visit.setArrivalTimestamp(arrival);
        visit.setEncounterDate(arrival);
        if (appointment != null) {
            visit.setDepartment(appointment.getDepartment());
            visit.setStaff(appointment.getStaff());
        }
        if (reason != null && !reason.isBlank()) {
            visit.setChiefComplaint(reason);
            visit.setDeskChiefComplaint(reason);
        }
        return visit;
    }

    public static Optional<TariffResolver.Tariff> preview(TariffResolver tariffResolver, UUID hospitalId,
            Appointment appointment, CheckInVisitType visitType, LocalDateTime now) {
        LocalDate day = tariffResolver.businessDayOf(now);
        Encounter visit = checkInVisit(appointment, null, now);
        var keys = ConsultationTariffContext.keysFor(visit,
            tariffResolver.businessTimeOf(now), tariffResolver.bookingKind(appointment, hospitalId), visitType.tariff);
        Optional<TariffResolver.Tariff> tariff = Optional.empty();
        for (var key : keys) {
            tariff = tariffResolver.peek(hospitalId, com.example.hms.enums.PriceListLinkType.SYSTEM, key.name(), day)
                .map(item -> ConsultationTariffContext.labelFallback(keys, key, item));
            if (tariff.isPresent()) {
                break;
            }
        }
        return tariff;
    }
}
