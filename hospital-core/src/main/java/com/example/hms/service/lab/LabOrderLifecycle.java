package com.example.hms.service.lab;

import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.LabSpecimenStatus;

import java.util.EnumSet;
import java.util.Set;

/**
 * Forward-only advancement of a lab order by the workflow itself.
 *
 * <p>{@code POST /lab-orders/{id}/transition} is the hand-driven state
 * machine: one step at a time, role-checked per step, and nothing in the
 * portal calls it. So before this class nothing ever moved an order past
 * ORDERED — a released result sat on an order the ordering doctor's review
 * queue (which keys on COMPLETED) would never show.
 *
 * <p>The specimen and result services now advance the order as a side effect
 * of the clinical event that implies the state: a collected specimen means
 * COLLECTED, a received one RECEIVED, an entered result RESULTED, the last
 * released result COMPLETED. These are consequences, not requests, so they do
 * not go through the per-step transition table: an event may skip states the
 * lab never recorded explicitly (a result entered on an order whose specimen
 * was never logged still means the order is RESULTED), and it never moves an
 * order backwards or out of a terminal state.
 */
public final class LabOrderLifecycle {

    /** States the workflow never leaves on its own. */
    private static final Set<LabOrderStatus> TERMINAL =
        EnumSet.of(LabOrderStatus.COMPLETED, LabOrderStatus.CANCELLED, LabOrderStatus.ENTERED_IN_ERROR);

    /**
     * How far through the workflow each state is.
     *
     * <p>Declared here rather than read from {@code ordinal()}: with ordinals,
     * inserting a value into the middle of {@link LabOrderStatus} silently
     * re-orders the workflow and reinstates the bug this class exists to fix,
     * with nothing failing. {@code everyStatusHasARank} in the test makes a new
     * enum value a compile-green but test-red change until someone decides
     * where it belongs.
     *
     * <p>CANCELLED is given the terminal rank: it is never a forward target
     * (see {@link #statusAfterForwardStep}), and ranking it low would let a
     * cancelled order be advanced.
     */
    private static final java.util.Map<LabOrderStatus, Integer> RANK =
        new java.util.EnumMap<>(java.util.Map.of(
            LabOrderStatus.ORDERED, 0,
            LabOrderStatus.PENDING, 1,
            LabOrderStatus.COLLECTED, 2,
            LabOrderStatus.RECEIVED, 3,
            LabOrderStatus.IN_PROGRESS, 4,
            LabOrderStatus.RESULTED, 5,
            LabOrderStatus.VERIFIED, 6,
            LabOrderStatus.COMPLETED, 7,
            LabOrderStatus.CANCELLED, 7,
            // QA D820: terminal like CANCELLED, and never re-opened by a result.
            LabOrderStatus.ENTERED_IN_ERROR, 7));

    /** The workflow position of {@code status}; visible for the coverage test. */
    static Integer rankOf(LabOrderStatus status) {
        return RANK.get(status);
    }

    private LabOrderLifecycle() {
    }

    /**
     * States a NEW result re-opens: the order was finished with, and something
     * has come back anyway.
     *
     * <p>Read only by {@link #statusAfterNewResult}. There is deliberately no
     * method that re-opens an order by mutating it: the entry path writes the
     * status through a compare-and-set statement, and an entity-mutating
     * sibling is exactly how that write came to be swallowed by a stale
     * snapshot.
     *
     * <p>VERIFIED belongs here with COMPLETED. It is not merely a stage on the
     * way: {@code EncounterServiceImpl.LAB_TERMINAL} counts VERIFIED as done,
     * so an encounter can be closed over it. A result entered on a VERIFIED
     * order used to be neither re-opened (only COMPLETED was) nor advanced
     * (VERIFIED is already past RESULTED), which left the order parked in a
     * terminal state carrying an unreleased result nobody was going to be
     * shown. CANCELLED is excluded: a cancelled order is a decision somebody
     * made, and a stray result does not overturn it.
     */
    private static final Set<LabOrderStatus> REOPENABLE =
        EnumSet.of(LabOrderStatus.VERIFIED, LabOrderStatus.COMPLETED);

    /**
     * What a newly entered result should move {@code current} to, or
     * {@code null} when it should not move at all.
     *
     * <p>The decision, separated from the writing of it: the entry path writes
     * the status with a compare-and-set statement rather than through the
     * entity (see {@code LabOrderRepository.updateStatusFrom}), so it needs
     * the verdict before it has anything to mutate.
     *
     * <p>A {@code null} current status yields no move. The caller would write
     * it with {@code expected = null}, and {@code status = null} matches no
     * row in SQL, so the statement is a guaranteed no-op — a branch that could
     * only ever log that it had moved an order it had not. A lab order always
     * has a status ({@code @PrePersist} defaults it to ORDERED); a null here
     * means the row is gone, which is not this path's business to repair.
     */
    public static LabOrderStatus statusAfterNewResult(LabOrderStatus current) {
        if (current == null || current == LabOrderStatus.CANCELLED
                || current == LabOrderStatus.ENTERED_IN_ERROR) {
            return null;
        }
        if (REOPENABLE.contains(current)) {
            return LabOrderStatus.RESULTED;
        }
        Integer currentRank = RANK.get(current);
        Integer resultedRank = RANK.get(LabOrderStatus.RESULTED);
        return (currentRank != null && currentRank < resultedRank) ? LabOrderStatus.RESULTED : null;
    }

    /**
     * What the release of the LAST outstanding result should move
     * {@code current} to, or {@code null} when it should not move.
     *
     * <p>Decided from the status committed in the database, read under the
     * order's write lock — not from an instance loaded before it. A
     * concurrent re-open (an amendment landing while this release runs) is
     * therefore visible: the order completes from RESULTED as it should,
     * rather than being advanced from a stale value and stranded with every
     * result released and nothing left to move it.
     */
    public static LabOrderStatus statusAfterAllResultsReleased(LabOrderStatus current) {
        if (current == null || TERMINAL.contains(current)) {
            return null;
        }
        Integer currentRank = RANK.get(current);
        Integer completedRank = RANK.get(LabOrderStatus.COMPLETED);
        return (currentRank != null && currentRank < completedRank) ? LabOrderStatus.COMPLETED : null;
    }

    /**
     * Whether {@code target} is a forward step from {@code current}, and so
     * the status to write — or {@code null} when the order should not move.
     *
     * <p>A verdict, like its siblings, because nothing writes a lab order's
     * status through the entity any more: every path issues the compare-and-set
     * statement instead. The mutating {@code advance(order, target)} this
     * replaces is what let a pre-lock snapshot decide, and then quietly
     * swallow or over-write the decision.
     *
     * @return {@code target} when the move is forward and legal; {@code null}
     *         when the order is already at or past it, is terminal, or
     *         {@code target} is CANCELLED (cancellation is a decision, never a
     *         side effect of a specimen or a result)
     */
    public static LabOrderStatus statusAfterForwardStep(LabOrderStatus current, LabOrderStatus target) {
        if (target == null || target == LabOrderStatus.CANCELLED
                || target == LabOrderStatus.ENTERED_IN_ERROR) {
            return null;
        }
        Integer targetRank = RANK.get(target);
        if (targetRank == null || current == null) {
            // A null current yields no move, like statusAfterNewResult: the
            // caller writes the verdict with an absent expected value, and a
            // comparison against an absent status matches no row in SQL, so
            // the statement could only ever be a no-op that then logged a
            // concurrent move nobody made. A lab order always has a status
            // (@PrePersist defaults it); absent here means the row is gone.
            return null;
        }
        Integer currentRank = RANK.get(current);
        if (TERMINAL.contains(current) || (currentRank != null && currentRank >= targetRank)) {
            return null;
        }
        return target;
    }

    /**
     * QA D6504 (r94): what deleting the order's LAST result moves {@code current} to, or {@code null} when it
     * should not move. A result is deleted only before release, so the order sits at RESULTED (or VERIFIED, by
     * auto-verification). It goes back exactly as far as its specimens show it went before the result: a
     * specimen received by the laboratory, IN_PROGRESS (analysis); one collected and not yet received,
     * COLLECTED; none (a point-of-care test, or a result that arrived with no specimen logged), ORDERED. A
     * rejected specimen counts as none. Never a state the order did not reach: an order that never had a
     * specimen does not read as « in analysis ». Any other current state is left alone.
     *
     * @param specimens the statuses of the order's specimens (empty when it has none)
     */
    public static LabOrderStatus statusAfterLastResultDeleted(LabOrderStatus current,
                                                              java.util.Collection<LabSpecimenStatus> specimens) {
        if (current != LabOrderStatus.RESULTED && current != LabOrderStatus.VERIFIED) {
            return null;
        }
        java.util.Collection<LabSpecimenStatus> seen = specimens == null ? java.util.List.of() : specimens;
        if (seen.stream().anyMatch(RECEIVED_SPECIMENS::contains)) {
            return LabOrderStatus.IN_PROGRESS;
        }
        if (seen.stream().anyMatch(COLLECTED_SPECIMENS::contains)) {
            return LabOrderStatus.COLLECTED;
        }
        return LabOrderStatus.ORDERED;
    }

    /** Specimens the laboratory has in hand: the order was in analysis. */
    private static final Set<LabSpecimenStatus> RECEIVED_SPECIMENS =
        EnumSet.of(LabSpecimenStatus.RECEIVED, LabSpecimenStatus.PROCESSING, LabSpecimenStatus.COMPLETED);
    /** Specimens taken from the patient and not yet received. */
    private static final Set<LabSpecimenStatus> COLLECTED_SPECIMENS =
        EnumSet.of(LabSpecimenStatus.COLLECTED, LabSpecimenStatus.IN_TRANSIT);

    /**
     * States a specimen rejection sends back to awaiting collection (QA D962):
     * the specimen is on its way or in the laboratory, and no result exists.
     */
    private static final Set<LabOrderStatus> RECOLLECTABLE = EnumSet.of(
        // Not PENDING: that is "acknowledged, awaiting collection" already, and
        // moving it back to ORDERED would un-acknowledge it (review of #975).
        LabOrderStatus.COLLECTED, LabOrderStatus.RECEIVED, LabOrderStatus.IN_PROGRESS);

    /**
     * Whether an order at {@code current} may have a specimen rejected: not
     * once a result exists (RESULTED, VERIFIED, COMPLETED), since a result
     * from the specimen is corrected, not un-sampled; not on a void; not on a
     * cancelled order (review of #975: nobody wants a new sample for it, and
     * the rejection would page the clinician for one).
     */
    public static boolean acceptsSpecimenRejection(LabOrderStatus current) {
        return current != null && current != LabOrderStatus.ENTERED_IN_ERROR
            && current != LabOrderStatus.CANCELLED
            && current != LabOrderStatus.RESULTED && current != LabOrderStatus.VERIFIED
            && current != LabOrderStatus.COMPLETED;
    }

    /**
     * QA D1109: whether an order at {@code current} takes a NEW specimen.
     * Only while it awaits or is in analysis (ORDERED to IN_PROGRESS): once a
     * result exists (RESULTED, VERIFIED, COMPLETED) the order is answered - a
     * repeat analysis is a new order, a wrong value a correction - and a
     * cancelled or voided order takes nothing. A collection on a released
     * order left a dangling tube with an accession number nobody would run.
     */
    public static boolean acceptsNewSpecimen(LabOrderStatus current) {
        // A null status is an order not yet stamped (@PrePersist makes it
        // ORDERED); there is nothing to refuse it on.
        return current == null || (!TERMINAL.contains(current)
            && current != LabOrderStatus.RESULTED && current != LabOrderStatus.VERIFIED);
    }

    /**
     * QA D1109: whether a specimen already collected for an order at
     * {@code current} may still be received: not on a cancelled or voided
     * order (the receipt queues an analyser work order for it).
     */
    public static boolean acceptsSpecimenReceipt(LabOrderStatus current) {
        return current != LabOrderStatus.CANCELLED && current != LabOrderStatus.ENTERED_IN_ERROR;
    }

    /**
     * QA D962: what the rejection of the order's last live specimen moves
     * {@code current} to — back to ORDERED, awaiting a new collection — or
     * {@code null} when it should not move (already awaiting collection,
     * cancelled, or past the point a rejection can undo). The ONE backward
     * step the workflow takes, and it is a verdict like the others, written by
     * the caller's compare-and-set statement.
     */
    public static LabOrderStatus statusAfterSpecimenRejected(LabOrderStatus current) {
        return current != null && RECOLLECTABLE.contains(current) ? LabOrderStatus.ORDERED : null;
    }
}
