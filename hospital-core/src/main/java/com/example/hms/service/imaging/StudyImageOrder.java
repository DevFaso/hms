package com.example.hms.service.imaging;

import com.example.hms.model.ImagingStudyImage;

import java.util.Comparator;
import java.util.Locale;

final class StudyImageOrder {
    private StudyImageOrder() {}

    static final Comparator<ImagingStudyImage> BY_CAPTION = Comparator
        .comparing(StudyImageOrder::caption, Comparator.nullsLast(Comparator.naturalOrder()))
        .thenComparing(ImagingStudyImage::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
        .thenComparing(ImagingStudyImage::getId);

    private static String caption(ImagingStudyImage image) {
        String caption = image.getCaption();
        return caption == null || caption.isBlank() ? null : caption.strip().toLowerCase(Locale.ROOT);
    }
}
