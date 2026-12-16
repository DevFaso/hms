package com.example.hms.service;

import com.example.hms.model.Prescription;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Display only. The product label saved with the order is the strength snapshot.
 * A later catalogue edit, a dispense quantity or a parenthesis in the dose alone
 * cannot establish the strength of a unit. Leave unrecognised instructions intact.
 */
public final class PatientDose {
    private static final String NUMBER = "\\d{1,6}(?:[.,]\\d{1,4})?";
    private static final Pattern BARE_RANGE = Pattern.compile(
        NUMBER + "\\s*+[-\\u2010-\\u2015\\u2212]\\s*+" + NUMBER);
    private static final String AMOUNTS = "(" + NUMBER + "(?:/" + NUMBER + "){0,3})";
    private static final String UNIT = "(mg|g|mcg|µg|μg)";
    private static final String FORM = "((?:comprim[ée]|comprimido|tablet|tab|capsule|gélule|cápsula)s{0,1}|cp)";
    private static final Pattern PRODUCT = Pattern.compile(
        "[^\\d]+?\\s+" + AMOUNTS + "\\s*" + UNIT + "(?:\\s+\\(?" + FORM + "\\)?)?",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern INTAKE = Pattern.compile(
        "([1-9]\\d{0,2})\\s+" + FORM + "(?:\\s*\\(" + AMOUNTS + "\\s*" + UNIT + "\\))?",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private PatientDose() {
    }

    public static String forDocument(Prescription rx, String original) {
        String shown = display(rx);
        return java.util.Objects.equals(shown, rx.getDosage()) ? original : shown;
    }

    public static String display(Prescription rx) {
        String name = rx.getMedicationName();
        String label = rx.getMedicationDisplayName();
        String dose = rx.getDosage();
        if (dose != null && rx.getDoseUnit() != null && !rx.getDoseUnit().isBlank()) {
            // Patients need both endpoints. Restore a separately stored unit without choosing a count.
            if (BARE_RANGE.matcher(dose.strip()).matches()) {
                return dose.strip() + " " + rx.getDoseUnit();
            }
            if (dose.matches(NUMBER)) {
                dose += " " + rx.getDoseUnit();
            }
        }
        if (label != null && !label.isBlank() && name != null && !name.isBlank() && !name.equals(label)) {
            return dose;
        }
        return display(name == null || name.isBlank() ? label : name, dose);
    }

    public static String display(String name, String dose) {
        if (name == null || dose == null) {
            return dose;
        }
        var product = PRODUCT.matcher(name.strip());
        // Only a single whole intake matches. Ranges with units or instructions stay verbatim.
        var intake = INTAKE.matcher(dose.strip());
        if (!product.matches() || !intake.matches()) {
            return dose;
        }
        String form = intake.group(2).toLowerCase(Locale.ROOT);
        String productForm = product.group(3);
        if (productForm != null && capsule(form) != capsule(productForm.toLowerCase(Locale.ROOT))) {
            return dose;
        }
        String amounts = product.group(1);
        String unit = product.group(2);
        if (intake.group(3) != null && !unit.equals(intake.group(4))) {
            return dose;
        }
        if (!consistent(amounts, intake.group(3), new BigDecimal(intake.group(1)))) {
            return dose;
        }
        String connector = form.startsWith("tab") || form.startsWith("capsule") ? " of " : " de ";
        return intake.group(1) + " " + intake.group(2) + connector + amounts + " " + unit;
    }

    private static boolean capsule(String form) {
        return form.startsWith("cap") || form.startsWith("cá") || form.startsWith("gél");
    }

    // Every ingredient must agree on the same interpretation (per unit or total).
    private static boolean consistent(String strength, String stated, BigDecimal count) {
        String[] units = strength.split("/");
        String[] values = stated == null ? units : stated.split("/");
        if (units.length != values.length) {
            return false;
        }
        boolean each = true;
        boolean total = true;
        for (int i = 0; i < units.length; i++) {
            BigDecimal unit = new BigDecimal(units[i].replace(',', '.'));
            BigDecimal value = new BigDecimal(values[i].replace(',', '.'));
            if (unit.signum() <= 0) {
                return false;
            }
            each &= unit.compareTo(value) == 0;
            total &= unit.multiply(count).compareTo(value) == 0;
        }
        return each || total;
    }
}
