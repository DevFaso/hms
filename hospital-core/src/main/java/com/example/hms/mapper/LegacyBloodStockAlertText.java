package com.example.hms.mapper;

import com.example.hms.model.InBasketItem;
import com.example.hms.service.i18n.NotificationLocalizer;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Read-time projection of the exact pre-message-key blood stock alert format. No stored text is rewritten. */
final class LegacyBloodStockAlertText {
    private static final String PREFIX = "transfusion.stock.alert.";
    private static final List<String> PRODUCTS = List.of("WHOLE_BLOOD", "PACKED_RED_CELLS",
        "FRESH_FROZEN_PLASMA", "PLATELETS", "CRYOPRECIPITATE");
    private static final Pattern TITLE = Pattern.compile(
        "^Alerte de stock sanguin : (.+), (AB|A|B|O) (POSITIVE|NEGATIVE|positif|négatif)$");
    private static final Pattern BODY = Pattern.compile(
        "^Unités disponibles : ([0-9]{1,9})\\. Unités proches de la péremption : ([0-9]{1,9})\\. Délai en jours : ([0-9]{1,9})\\.$");

    private LegacyBloodStockAlertText() { }

    static String render(InBasketItem item, String stored, boolean title, NotificationLocalizer localizer, Locale locale) {
        if (!"BLOOD_STOCK_ALERT".equals(item.getReferenceType()) || item.getTitle() == null) return stored;
        var match = TITLE.matcher(item.getTitle());
        if (!match.matches()) return stored;
        String product = productCode(match.group(1), localizer);
        if (product == null) return stored;
        if (title) {
            String rh = List.of("POSITIVE", "positif").contains(match.group(3)) ? "POSITIVE" : "NEGATIVE";
            return localizer.render("transfusion.stock.alert.title", List.of(NotificationLocalizer.key(PREFIX + "product." + product),
                match.group(2), NotificationLocalizer.key(PREFIX + "rh." + rh)), locale);
        }
        if (stored == null) return null;
        var body = BODY.matcher(stored);
        if (!body.matches()) return stored;
        return localizer.render("transfusion.stock.alert.legacy.body", List.of(Integer.parseInt(body.group(1)),
            Integer.parseInt(body.group(2)), Integer.parseInt(body.group(3))), locale);
    }

    private static String productCode(String stored, NotificationLocalizer localizer) {
        for (String code : PRODUCTS) {
            if (code.equals(stored) || localizer.render(PREFIX + "product." + code, List.of(), Locale.FRENCH).equals(stored)) {
                return code;
            }
        }
        return null;
    }
}
