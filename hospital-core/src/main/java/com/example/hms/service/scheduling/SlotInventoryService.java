package com.example.hms.service.scheduling;

import com.example.hms.payload.dto.scheduling.AppointmentSlotDTO;
import com.example.hms.payload.dto.scheduling.SlotGenerationResultDTO;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Slot inventory (P2 #11) — foundation pass.
 *
 * <p>Scheduling could already book an Appointment against an arbitrary
 * (staff, date, time). What nothing could do was answer "when is this clinician
 * next free for a 30-minute follow-up?", because nothing described what a clinic
 * session IS. That one missing question is what blocks patient self-scheduling,
 * waitlist auto-offer and utilisation reporting alike — they are three readings
 * of the same model.
 */
public interface SlotInventoryService {

    /**
     * Materialise slots from every active template over a date range.
     *
     * <p>Idempotent: re-running for an overlapping window creates nothing new,
     * which matters because the natural way to operate this is a rolling
     * horizon that always re-covers the days it already covered.
     */
    SlotGenerationResultDTO generate(LocalDate from, LocalDate to);

    /**
     * The nightly rolling horizon for ONE hospital, with no signed-in caller: from today at the hospital (its own
     * calendar day) over {@code horizonDays} days, through exactly the generation {@link #generate} runs (the same
     * practitioner checks, the same lock, the same idempotence: a slot that exists, closed by hand or not, stays
     * as it is).
     *
     * <p>Only for the scheduled job: the hospital is the argument, never a request's context, so no controller
     * may reach this. In its own transaction, so one hospital that fails rolls back alone.
     *
     * @return what was done, or empty when the hospital is not operating (switched off, suspended or archived,
     *     or its organisation is) and nothing was generated
     */
    java.util.Optional<SlotGenerationResultDTO> generateRollingHorizon(UUID hospitalId, int horizonDays);

    /**
     * Closes the practitioner's free slots still ahead at {@code hospitalId} that fall inside an approved leave there (called when a leave is
     * approved; generation does the same for the days it covers, and reopens them once the leave no longer
     * covers them). Booked and held slots, and slots closed by hand, are left as they are.
     *
     * @return how many slots were closed
     */
    int closeForApprovedLeave(UUID staffId, UUID hospitalId);

    /**
     * Whether the slot's practitioner is on approved leave, at the slot's hospital, over the slot's own time. For
     * callers that free a held slot themselves: such a slot is closed, not put back on sale. Not tenant-scoped:
     * the caller already holds the slot.
     */
    boolean coveredByApprovedLeave(com.example.hms.model.scheduling.AppointmentSlot slot);

    /** The longest window one generation covers, in days after its first day. */
    int MAX_GENERATION_DAYS = 180;

    /** The open-slot search this model exists to make possible. */
    List<AppointmentSlotDTO> searchOpen(UUID departmentId, UUID staffId, UUID visitTypeId,
                                        LocalDate from, LocalDate to, int limit);

    /**
     * QA D1390 (D1347 class): the same search, one page of {@code size} slots
     * (at most {@link #SEARCH_PAGE_MAX}) WITH the total of every open slot in
     * the window. The slot admin list asked for 200 and showed 182 (the
     * booked-over ones were filtered after the cut), with no notice.
     */
    org.springframework.data.domain.Page<AppointmentSlotDTO> searchOpenPage(UUID departmentId, UUID staffId,
                                                                           UUID visitTypeId, LocalDate from,
                                                                           LocalDate to, int page, int size);

    /** QA D1390: the largest page {@link #searchOpenPage} answers. */
    int SEARCH_PAGE_MAX = 200;

    /** QA D1390: the longest window one paged search reads (the generation horizon). */
    int MAX_SEARCH_DAYS = 180;

    /**
     * Reserve a slot briefly while a booking completes.
     *
     * <p>Booking is not instantaneous — choosing a time, confirming details and
     * paying takes minutes — and without a hold two people can be offered the
     * same moment and only one can have it.
     */
    AppointmentSlotDTO hold(UUID slotId, int holdMinutes);

    /** Release a hold early, when the patient backs out rather than times out. */
    AppointmentSlotDTO release(UUID slotId);

    /** Take a slot out of circulation — leave, a meeting, an equipment outage. */
    AppointmentSlotDTO block(UUID slotId, String reason);

    /** Reclaim holds whose window has passed. Returns how many were freed. */
    int reclaimExpiredHolds();

    /**
     * Book a slot: create a normal Appointment and stamp the slot BOOKED
     * (P3 #22). The appointment owns the time from that moment — slots are
     * pure capacity inventory, and cancelling the appointment is what frees
     * the slot again.
     */
    AppointmentSlotDTO book(UUID slotId, UUID patientId, String reason);

    /**
     * Free the slot an appointment was booked from, if any. Called by the
     * appointment lifecycle on cancel/reschedule — deliberately not
     * tenant-scoped, because the caller has already authorised the
     * appointment change and the slot must follow it.
     *
     * @return how many slots were freed (0 or 1)
     */
    int releaseForAppointment(UUID appointmentId);
}
