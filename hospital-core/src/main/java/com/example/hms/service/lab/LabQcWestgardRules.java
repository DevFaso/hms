package com.example.hms.service.lab;

import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;

import java.time.Duration;
import java.util.List;

/**
 * PROVISIONAL: the Westgard multirule read of a control, beyond the single-control 1-3s rule.
 *
 * <p>Each control is read as its distance from the laboratory director's target in SDs (its z-score). The rules
 * are the classic set of Westgard, Barry, Hunt and Groth (Clin Chem 1981), applied the way a computer applies
 * them: every rule is checked on every control, without waiting for a 1-2s warning to open the inspection
 * (the warning step exists to spare manual work; software does not need it).
 *
 * <ul>
 *   <li><b>1-3s</b> (reject): one control beyond 3 SD. Random error or a gross mistake.</li>
 *   <li><b>2-2s</b> (reject): two consecutive controls beyond 2 SD on the same side of the mean. Read across
 *       runs on the same control level (this control and the one before it) and within the run across levels
 *       (this control and the other level of the same run). Systematic error.</li>
 *   <li><b>R-4s</b> (reject): within one run, the controls of the two levels stand more than 4 SD apart.
 *       Random error. Only ever read inside a run: between runs the range also carries the systematic shift
 *       the other rules look for.</li>
 *   <li><b>4-1s</b> (reject): four consecutive controls of the same level beyond 1 SD on the same side.
 *       Systematic error. The classic multirule rejects on it, and so does this one; some laboratories keep it
 *       as a warning on a stable method, which is their director's call when the rule set is signed off.</li>
 *   <li><b>1-2s</b> (warning): one control beyond 2 SD and no rejection rule broken. The operator decides.</li>
 * </ul>
 *
 * <p>Every limit is strict: a control exactly on 2 SD is inside 2 SD, as {@code LabQcStatistics} already reads it.
 * A control with no usable target has no z-score: it breaks no rule, and it ends the sequence of consecutive
 * controls, since nothing says on which side it stood.
 *
 * <p>The sequence is not restarted by a rejected run. After a rejection the laboratory corrects the method and
 * runs the control again: a control back inside the limits ends the sequence by itself, and one that is still
 * out is still out.
 */
@ProvisionalRule(ClinicalRuleSetKey.LAB_QC_REJECTION)
public final class LabQcWestgardRules {

    public static final String RULE_1_3S = "1_3S";
    public static final String RULE_2_2S = "2_2S";
    public static final String RULE_R_4S = "R_4S";
    public static final String RULE_4_1S = "4_1S";
    /** The warning: recorded so the dashboard shows it, never a rejection. */
    public static final String RULE_1_2S = "1_2S";

    /** The refusal of an acceptance a multirule excludes, on the decision field; its argument names the rule. */
    public static final String REFUSAL_KEY = "lab.qc.westgardNotAccepted";

    /**
     * Two controls belong to the same run when they were recorded within this time of each other. The two
     * levels of a run are measured back to back; an hour leaves room for their entry by hand.
     */
    public static final Duration SAME_RUN_WINDOW = Duration.ofHours(1);

    /** How many earlier controls of the same level the longest rule (4-1s) reads. */
    public static final int HISTORY_NEEDED = 3;

    private LabQcWestgardRules() {
    }

    /**
     * The rule this control breaks, the most severe first, or null when it breaks none.
     *
     * @param current       this control's z-score; null when it has no usable target
     * @param earlierSameLevel the z-scores of the earlier controls of the same test and level, newest first;
     *                      a null entry is a control that had no target
     * @param sameRunOtherLevels the z-scores of the other levels' controls of the same run
     */
    public static String evaluate(Double current, List<Double> earlierSameLevel, List<Double> sameRunOtherLevels) {
        if (current == null) {
            return null;
        }
        double z = current;
        if (Math.abs(z) > 3.0) {
            return RULE_1_3S;
        }
        if (breaks22s(z, earlierSameLevel, sameRunOtherLevels)) {
            return RULE_2_2S;
        }
        if (breaksR4s(z, sameRunOtherLevels)) {
            return RULE_R_4S;
        }
        if (breaks41s(z, earlierSameLevel)) {
            return RULE_4_1S;
        }
        return Math.abs(z) > 2.0 ? RULE_1_2S : null;
    }

    /** True for the rules that reject the run; false for the warning and for no rule at all. */
    public static boolean rejects(String rule) {
        return rule != null && !RULE_1_2S.equals(rule);
    }

    /** The rule as laboratories write it: 1-3s, 2-2s, R-4s, 4-1s, 1-2s. */
    public static String displayName(String rule) {
        return rule == null ? null : rule.replace('_', '-').replace("S", "s");
    }

    private static boolean breaks22s(double z, List<Double> earlierSameLevel, List<Double> sameRunOtherLevels) {
        if (Math.abs(z) <= 2.0) {
            return false;
        }
        Double previous = earlierSameLevel == null || earlierSameLevel.isEmpty() ? null : earlierSameLevel.get(0);
        if (beyondOnSameSide(previous, z, 2.0)) {
            return true;
        }
        if (sameRunOtherLevels != null) {
            for (Double other : sameRunOtherLevels) {
                if (beyondOnSameSide(other, z, 2.0)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean breaksR4s(double z, List<Double> sameRunOtherLevels) {
        if (sameRunOtherLevels == null) {
            return false;
        }
        for (Double other : sameRunOtherLevels) {
            if (other != null && Math.abs(z - other) > 4.0) {
                return true;
            }
        }
        return false;
    }

    private static boolean breaks41s(double z, List<Double> earlierSameLevel) {
        if (Math.abs(z) <= 1.0 || earlierSameLevel == null || earlierSameLevel.size() < HISTORY_NEEDED) {
            return false;
        }
        for (int i = 0; i < HISTORY_NEEDED; i++) {
            if (!beyondOnSameSide(earlierSameLevel.get(i), z, 1.0)) {
                return false;
            }
        }
        return true;
    }

    /** The other control is beyond the limit, on the side of the mean where this one stands. */
    private static boolean beyondOnSameSide(Double other, double z, double limit) {
        return other != null && Math.abs(other) > limit && Math.signum(other) == Math.signum(z);
    }
}
