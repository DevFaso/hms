package com.example.hms.i18n;

import com.example.hms.model.User;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.BloodUnitRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InBasketService;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.service.scheduled.BloodStockAlertOccurrences;
import com.example.hms.service.scheduled.BloodStockAlertScheduler;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;

/**
 * QA D5700: the blood-stock alerts read « WHOLE_BLOOD, B NEGATIVE » in every language. A title or a body that
 * a server composes carries no enum name: it carries a key the reader's language renders.
 */
@DisplayName("D5700: no server-composed In-Basket text carries a raw enum name")
class ServerComposedTextNoRawEnumGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern ENUM_TOKEN = Pattern.compile("[A-Z]{2,}(_[A-Z]+)+");
    /** An argument array of a notice, up to its closing brace. */
    private static final Pattern ARG_ARRAY = Pattern.compile("Object\\[\\]\\s++\\w*(?:[aA]rgs|title|body)\\w*\\s*+=\\s*+\\{([^;]*+)\\}\\s*+;");
    private static final Pattern RAW_ENUM_ARG = Pattern.compile("\\.name\\(\\)|\\.getProduct\\(\\)|\\.getRh\\(\\)|\\.getStatus\\(\\)|\\.getPriority\\(\\)");

    /** Arguments that are a code printed identically in every language, each with its reason. */
    private static final Map<String, String> CODES = Map.of(
        "PositiveAntibodyScreenService.java",
        "the vital-urgency level UVI / UV is the national triage code, written the same in every language");

    @Test
    @DisplayName("the stock alert renders without an enum name in English, French and Spanish, for every product and Rh")
    void stockAlertTextHasNoRawEnumName() {
        var localizer = new NotificationLocalizer(TestMessageSources.bundles());
        var clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);
        var items = new ArrayList<CreateInBasketItemRequest>();
        for (var product : com.example.hms.enums.BloodProductType.values()) {
            for (var rh : com.example.hms.enums.RhFactor.values()) {
                for (long[] counts : new long[][] {{1, 0}, {9, 2}, {0, 3}}) {
                    items.add(stockItem(product.name(), rh.name(), counts[0], counts[1], clock));
                }
            }
        }
        assertThat(items).hasSize(30);
        List<String> problems = new ArrayList<>();
        for (var item : items) {
            for (Locale locale : new Locale[] {Locale.ENGLISH, Locale.FRENCH, Locale.forLanguageTag("es")}) {
                for (String text : new String[] {
                    localizer.render(item.getTitleKey(), asList(item.getTitleArgs()), locale),
                    localizer.render(item.getBodyKey(), asList(item.getBodyArgs()), locale),
                    item.getTitle(), item.getBody()}) {
                    if (ENUM_TOKEN.matcher(text).find()) {
                        problems.add(locale + ": " + text);
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
        var french = localizer.render(items.get(0).getTitleKey(), asList(items.get(0).getTitleArgs()), Locale.FRENCH);
        assertThat(french).isEqualTo("Alerte de stock sanguin : Sang total, A positif");
        var english = localizer.render(items.get(0).getTitleKey(), asList(items.get(0).getTitleArgs()), Locale.ENGLISH);
        assertThat(english).isEqualTo("Blood stock alert: Whole blood, A positive");
    }

    @Test
    @DisplayName("the stock alert body says the reason and the threshold in plain words (D5702)")
    void stockAlertBodyStatesReasonAndThreshold() {
        var localizer = new NotificationLocalizer(TestMessageSources.bundles());
        var clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);
        var low = stockItem("WHOLE_BLOOD", "NEGATIVE", 1, 0, clock);
        assertThat(localizer.render(low.getBodyKey(), asList(low.getBodyArgs()), Locale.FRENCH))
            .isEqualTo("Stock bas : 1 poche disponible (seuil : 2).");
        var expiring = stockItem("WHOLE_BLOOD", "NEGATIVE", 9, 2, clock);
        assertThat(localizer.render(expiring.getBodyKey(), asList(expiring.getBodyArgs()), Locale.FRENCH))
            .isEqualTo("2 poches expirent dans un délai de 7 jours.")
            .doesNotContain("Délai en jours");
        var both = stockItem("WHOLE_BLOOD", "NEGATIVE", 0, 1, clock);
        assertThat(localizer.render(both.getBodyKey(), asList(both.getBodyArgs()), Locale.ENGLISH))
            .isEqualTo("Low stock: no unit available (threshold: 2). 1 unit expires within 7 days.");
    }

    @Test
    @DisplayName("no In-Basket producer hands an enum name or a raw enum getter to an argument array")
    void noProducerStoresAnEnumNameAsAnArgument() throws IOException {
        List<String> problems = new ArrayList<>();
        int scanned = 0;
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (!source.contains("setTitleKey") && !source.contains("titleKey(")
                    && !source.contains("setBodyKey") && !source.contains("bodyKey(")) {
                    continue;
                }
                scanned++;
                String name = file.getFileName().toString();
                var matcher = ARG_ARRAY.matcher(source);
                while (matcher.find()) {
                    if (RAW_ENUM_ARG.matcher(matcher.group(1)).find() && !CODES.containsKey(name)) {
                        problems.add(name + ": " + matcher.group(1).strip());
                    }
                }
            }
        }
        assertThat(scanned).as("producers of keyed text read").isGreaterThanOrEqualTo(15);
        assertThat(problems).as("an enum is stored as a key the reader's language renders" + SourceScan.MANDATE).isEmpty();
    }

    private static List<Object> asList(Object[] args) {
        return NotificationLocalizer.storable(args);
    }

    private static CreateInBasketItemRequest stockItem(String product, String rh, long available, long expiring, Clock clock) {
        var stock = mock(BloodUnitRepository.class);
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        var inbox = mock(InBasketService.class);
        var occurrences = mock(BloodStockAlertOccurrences.class);
        var group = mock(BloodUnitRepository.StockLevel.class);
        var hospital = UUID.randomUUID();
        when(group.getHospitalId()).thenReturn(hospital);
        when(group.getProduct()).thenReturn(product);
        when(group.getAbo()).thenReturn("A");
        when(group.getRh()).thenReturn(rh);
        when(group.getAvailable()).thenReturn(available);
        when(group.getExpiring()).thenReturn(expiring);
        var today = LocalDate.now(clock);
        var thresholds = new com.example.hms.service.transfusion.BloodStockThresholds(2, 7);
        when(occurrences.observe(group, thresholds)).thenReturn(UUID.randomUUID());
        when(stock.findStockLevels(today, today.plusDays(7))).thenReturn(List.of(group));
        var user = new User();
        user.setId(UUID.randomUUID());
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(eq(hospital), anySet())).thenReturn(List.of(user));
        new BloodStockAlertScheduler(stock, assignments, inbox, clock, occurrences,
            org.springframework.transaction.support.TransactionOperations.withoutTransaction(), thresholds).sweep();
        var captor = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inbox, times(1)).createItem(captor.capture());
        return captor.getValue();
    }
}
