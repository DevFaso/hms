package com.example.hms.mapper;

import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.InBasketItem;
import com.example.hms.service.i18n.NotificationLocalizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class LegacyBloodStockAlertTextTest {
    private final NotificationLocalizer text = new NotificationLocalizer(TestMessageSources.bundles());
    private final InBasketMapper mapper = new InBasketMapper(text);
    private static final String BODY = "Unités disponibles : 2. Unités proches de la péremption : 0. Délai en jours : 7.";

    @AfterEach void resetLocale() { LocaleContextHolder.resetLocaleContext(); }

    @Test
    void everyLegacyProductIsLabelledInTheActualReadersLanguageWithoutRewritingTheItem() {
        for (String product : List.of("WHOLE_BLOOD", "PACKED_RED_CELLS", "FRESH_FROZEN_PLASMA", "PLATELETS", "CRYOPRECIPITATE")) {
            for (Locale locale : List.of(Locale.FRENCH, Locale.ENGLISH, Locale.forLanguageTag("es"))) {
                LocaleContextHolder.setLocale(locale);
                var item = item("Alerte de stock sanguin : " + product + ", AB NEGATIVE", BODY);
                String stored = item.getTitle();
                var dto = mapper.toDto(item);
                assertThat(dto.getTitle()).contains("AB").doesNotContain(product, "NEGATIVE");
                assertThat(dto.getBody()).contains("2", "7").doesNotContain("Unités disponibles", "{0}", "{1}", "{2}");
                assertThat(item.getTitle()).isEqualTo(stored);
                assertThat(item.getBody()).isEqualTo(BODY);
            }
        }
    }

    @Test
    void aOneDayWindowAndOneUnitUseSingularWordingInEachLanguage() {
        var old = "Unités disponibles : 1. Unités proches de la péremption : 1. Délai en jours : 1.";
        for (var locale : List.of(Locale.FRENCH, Locale.ENGLISH, Locale.forLanguageTag("es"))) {
            LocaleContextHolder.setLocale(locale);
            var body = mapper.toDto(item("Alerte de stock sanguin : WHOLE_BLOOD, B NEGATIVE", old)).getBody();
            String day = switch (locale.getLanguage()) {
                case "fr" -> "1 jour";
                case "es" -> "1 día";
                default -> "1 day";
            };
            assertThat(body).contains(day).doesNotContain("les 1", "1 jours", "1 days", "1 días", "{2}");
        }
    }

    @Test
    void theNewerFrenchStoredProductLabelAlsoChangesWithTheReader() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        var dto = mapper.toDto(item("Alerte de stock sanguin : Concentré de globules rouges, AB négatif", BODY));
        assertThat(dto.getTitle()).containsIgnoringCase("Packed red cells").containsIgnoringCase("negative");
    }

    @Test
    void unrecognisedTextOtherReferenceTypesAndNewMessageKeysStayOnTheirOwnPaths() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        var item = item("Texte libre WHOLE_BLOOD", "Message libre");
        assertThat(mapper.toDto(item).getTitle()).isEqualTo(item.getTitle());
        item = item("Alerte de stock sanguin : UNKNOWN, B NEGATIVE", BODY);
        assertThat(mapper.toDto(item).getTitle()).isEqualTo(item.getTitle());
        item = item("Alerte de stock sanguin : WHOLE_BLOOD, B NEGATIVE", BODY);
        item.setReferenceType("OTHER");
        assertThat(mapper.toDto(item).getTitle()).isEqualTo(item.getTitle());
        item.setReferenceType("BLOOD_STOCK_ALERT");
        item.setTitleKey("transfusion.stock.alert.title");
        item.setTitleArgs(List.of(NotificationLocalizer.key("transfusion.stock.alert.product.PLATELETS"), "O",
            NotificationLocalizer.key("transfusion.stock.alert.rh.POSITIVE")));
        assertThat(mapper.toDto(item).getTitle()).containsIgnoringCase("platelets").containsIgnoringCase("positive");
        item.setBody("Notes personnalisées : 2 poches à vérifier");
        assertThat(mapper.toDto(item).getBody()).isEqualTo(item.getBody());
    }

    private InBasketItem item(String title, String body) {
        return InBasketItem.builder().title(title).body(body).referenceType("BLOOD_STOCK_ALERT").build();
    }
}
