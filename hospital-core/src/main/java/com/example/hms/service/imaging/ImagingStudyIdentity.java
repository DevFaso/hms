package com.example.hms.service.imaging;

import com.example.hms.model.ImagingOrder;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * QA R116 RT1-L1: an order with no body region was a duplicate of every order of its modality: a pelvis
 * X-ray picked from a catalogue whose exams carry no region was flagged as a duplicate of a chest X-ray.
 * Without a region, the study is told apart by what was ordered: the same catalogue exam when both orders
 * name one, else the same exam name. Only when neither tells (no region, no exam named) does the modality
 * alone decide, as before: a possible duplicate is shown rather than missed.
 */
public final class ImagingStudyIdentity {

    private ImagingStudyIdentity() {
    }

    /**
     * Whether {@code candidate}, an order of the same patient, hospital and modality, is the same study as
     * one with this region, exam name and catalogue exam. A known region on both sides was already compared
     * by the query; this decides when one of them is unknown.
     */
    public static boolean sameStudy(ImagingOrder candidate, String bodyRegion, String studyType,
                                    UUID catalogueItemId) {
        String region = fold(bodyRegion);
        String candidateRegion = fold(candidate.getBodyRegion());
        if (region != null && candidateRegion != null) {
            return region.equals(candidateRegion);
        }
        if (catalogueItemId != null && candidate.getCatalogueItemId() != null) {
            return Objects.equals(catalogueItemId, candidate.getCatalogueItemId());
        }
        String exam = fold(studyType);
        String candidateExam = fold(candidate.getStudyType());
        if (exam != null && candidateExam != null) {
            return exam.equals(candidateExam);
        }
        return true;
    }

    private static String fold(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim().replaceAll("\\s+", " ");
        return trimmed.isEmpty() ? null : trimmed.toLowerCase(Locale.ROOT);
    }
}
