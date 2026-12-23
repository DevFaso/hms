package com.example.hms.service.pharmacy;

import com.example.hms.enums.InteractionSeverity;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.DrugInteraction;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.service.allergy.DrugClassAllergy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * QA R117-D-01: an ordered medicine as the interaction list reads it, for every check that reads that list
 * (prescribing, dispensing, the medicines timeline).
 *
 * <p>The list is keyed on drug codes, and a medicine registered on the catalogue screen has none: warfarin and
 * ibuprofen were ordered together with no word. A drug is therefore this one by its code OR by its name: the
 * ingredients of the catalogue item's names and of the name typed on the order, read as {@link OrderedDrugIdentity}
 * reads them, so "Ibuprofène", "Ibuprofeno" and "ibuprofen" are one drug.
 *
 * @param codes       the codes that name the drug, upper-case
 * @param ingredients the words of its names, in one spelling
 * @param inCatalogue whether a catalogue item says what the drug is
 */
public record InteractingDrug(Set<String> codes, Set<String> ingredients, boolean inCatalogue) {

    private static final Pattern IN_BRACKETS = Pattern.compile("\\([^)]*\\)");

    private static final Pattern NOT_A_WORD = Pattern.compile("[^a-z0-9]+");

    private static final Set<String> COTRIMOXAZOLE = Set.of("trimetoprim", "sulfametoxazol");

    /**
     * One substance under two names, in the spelling {@link OrderedDrugIdentity#ingredientsOf} gives: the INN beside
     * the United States name or the chemical one, and the words of the salts the list names.
     */
    private static final Map<String, Set<String>> SAME_SUBSTANCE = Map.ofEntries(
        Map.entry("acetilsalicilic", Set.of("aspirin")),
        Map.entry("acetilsalicilat", Set.of("aspirin")),
        Map.entry("rifampin", Set.of("rifampicin")),
        Map.entry("acetaminofen", Set.of("paracetamol")),
        Map.entry("albuterol", Set.of("salbutamol")),
        Map.entry("gliburid", Set.of("glibenclamid")),
        Map.entry("epinefrin", Set.of("adrenalin")),
        Map.entry("chlorur", Set.of("clorid")),
        Map.entry("clorur", Set.of("clorid")),
        Map.entry("chlorid", Set.of("clorid")),
        Map.entry("potasic", Set.of("potasium")),
        Map.entry("potasi", Set.of("potasium")),
        Map.entry("fenoximetilpenicilin", Set.of("penicilin", "v")),
        Map.entry("cotrimoxazol", COTRIMOXAZOLE),
        Map.entry("trimoxazol", COTRIMOXAZOLE));

    /** What an order names: its typed name and code, the catalogue item behind it, and any other code of the drug. */
    public static InteractingDrug of(String typedName, String orderCode, MedicationCatalogItem item, String rxnorm) {
        Set<String> codes = new HashSet<>();
        addCode(codes, rxnorm);
        // A hospital that numbers its medicines 1, 2, 3 must not have its own number read as another drug's code.
        boolean ownNumber = item != null && orderCode != null && orderCode.trim().equals(item.getCode())
            && orderCode.trim().chars().allMatch(Character::isDigit);
        if (!ownNumber) {
            addCode(codes, orderCode);
        }
        Set<String> ingredients = new HashSet<>();
        addNames(ingredients, typedName);
        if (item != null) {
            addCode(codes, item.getRxnormCode());
            addNames(ingredients, item.getGenericName());
            addNames(ingredients, item.getNameFr());
            addNames(ingredients, item.getBrandName());
        }
        return new InteractingDrug(Set.copyOf(codes), Set.copyOf(ingredients), item != null);
    }

    /** Whether this is the drug the list knows by this code and this name. */
    public boolean is(String listedCode, String listedName) {
        String code = codeForm(listedCode);
        if (code != null && codes.contains(code)) {
            return true;
        }
        Set<String> listed = new HashSet<>();
        if (listedName != null) {
            addIngredients(listed, IN_BRACKETS.matcher(listedName).replaceAll(" "));
        }
        return !listed.isEmpty() && ingredients.containsAll(listed);
    }

    /** Whether anything says what this drug is: the item, a code, or a name the list knows. */
    public boolean isIdentified(Collection<DrugInteraction> list) {
        return inCatalogue || !codes.isEmpty() || list.stream().anyMatch(row ->
            is(row.getDrug1Code(), row.getDrug1Name()) || is(row.getDrug2Code(), row.getDrug2Name()));
    }

    /**
     * The interactions of two drugs, each pair of drugs once, the most severe row of it: the list holds some drugs
     * under two codes, and one interaction is one warning.
     */
    public List<DrugInteraction> interactionsWith(InteractingDrug other, Collection<DrugInteraction> list) {
        Map<Set<Set<String>>, DrugInteraction> byPair = new LinkedHashMap<>();
        for (DrugInteraction row : list) {
            if (row.isActive() && isPairOf(row, other)) {
                byPair.merge(pairOf(row), row, InteractingDrug::moreSevere);
            }
        }
        return new ArrayList<>(byPair.values());
    }

    private boolean isPairOf(DrugInteraction row, InteractingDrug other) {
        return (is(row.getDrug1Code(), row.getDrug1Name()) && other.is(row.getDrug2Code(), row.getDrug2Name()))
            || (is(row.getDrug2Code(), row.getDrug2Name()) && other.is(row.getDrug1Code(), row.getDrug1Name()));
    }

    /** The two drugs of a row, whichever is written first; a row without a name is told apart by its codes. */
    public static Set<Set<String>> pairOf(DrugInteraction row) {
        Set<Set<String>> pair = new HashSet<>();
        pair.add(listedIdentity(row.getDrug1Code(), row.getDrug1Name()));
        pair.add(listedIdentity(row.getDrug2Code(), row.getDrug2Name()));
        return pair;
    }

    private static Set<String> listedIdentity(String code, String name) {
        Set<String> words = new HashSet<>();
        if (name != null) {
            words.add(DrugClassAllergy.normalize(name));
        }
        return words.isEmpty() || words.contains("") ? Set.of(String.valueOf(codeForm(code))) : words;
    }

    public static DrugInteraction moreSevere(DrugInteraction a, DrugInteraction b) {
        return rank(b.getSeverity()) > rank(a.getSeverity()) ? b : a;
    }

    private static int rank(InteractionSeverity severity) {
        if (severity == null) {
            return 0;
        }
        return switch (severity) {
            case CONTRAINDICATED -> 5;
            case MAJOR -> 4;
            case MODERATE -> 3;
            case MINOR -> 2;
            case UNKNOWN -> 1;
        };
    }

    /**
     * The catalogue item of each order, in their order, {@code null} where none is known: the item the order was
     * written from, else the one its code names, in the catalogue of {@code hospitalId}, which wrote these orders.
     */
    public static List<MedicationCatalogItem> itemsOf(List<Prescription> orders, UUID hospitalId,
                                                      MedicationCatalogItemRepository catalogue) {
        Set<UUID> ids = new HashSet<>();
        Set<String> codes = new HashSet<>();
        for (Prescription order : orders) {
            if (order.getMedicationCatalogItemId() != null) {
                ids.add(order.getMedicationCatalogItemId());
            }
            if (order.getMedicationCode() != null && !order.getMedicationCode().isBlank()) {
                codes.add(order.getMedicationCode());
            }
        }
        Map<UUID, MedicationCatalogItem> byId = new HashMap<>();
        Map<String, MedicationCatalogItem> byCode = new HashMap<>();
        if (hospitalId != null && !ids.isEmpty()) {
            catalogue.findByHospital_IdAndIdIn(hospitalId, ids).forEach(item -> byId.put(item.getId(), item));
        }
        if (hospitalId != null && !codes.isEmpty()) {
            catalogue.findByHospitalIdAndCodeIn(hospitalId, codes).forEach(item -> byCode.put(item.getCode(), item));
        }
        List<MedicationCatalogItem> items = new ArrayList<>(orders.size());
        for (Prescription order : orders) {
            MedicationCatalogItem item = byId.get(order.getMedicationCatalogItemId());
            items.add(item != null ? item : byCode.get(order.getMedicationCode()));
        }
        return items;
    }

    /**
     * QA R117-D-08: the words of a name or of a free text ("Paracétamol (urticaire)", "Aspirine : asthme"), each in
     * the one spelling and under the one name this record reads, a cited brand with its ingredients.
     */
    public static Set<String> wordsOf(String text) {
        Set<String> words = new HashSet<>();
        addNames(words, NOT_A_WORD.matcher(DrugClassAllergy.normalize(text)).replaceAll(" "));
        return words;
    }

    private static void addNames(Set<String> ingredients, String name) {
        if (name == null || name.isBlank()) {
            return;
        }
        addIngredients(ingredients, name);
        DrugClassAllergy.drugsOfCitedBrands(name).forEach(drug -> drug.forEach(word -> addWord(ingredients, word)));
    }

    private static void addIngredients(Set<String> ingredients, String name) {
        OrderedDrugIdentity.ingredientsOf(name).forEach(word -> addWord(ingredients, word));
    }

    private static void addWord(Set<String> ingredients, String word) {
        ingredients.addAll(SAME_SUBSTANCE.getOrDefault(word, Set.of(word)));
    }

    private static void addCode(Set<String> codes, String code) {
        String form = codeForm(code);
        if (form != null) {
            codes.add(form);
        }
    }

    private static String codeForm(String code) {
        return code == null || code.isBlank() ? null : code.trim().toUpperCase(Locale.ROOT);
    }
}
