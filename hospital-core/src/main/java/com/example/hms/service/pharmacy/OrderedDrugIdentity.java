package com.example.hms.service.pharmacy;

import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.service.allergy.DrugClassAllergy;

import java.util.Arrays;
import java.util.Set;

/**
 * QA D1223 (round 24, D1149/D1183 class): an order names its drug twice - the
 * name the prescriber typed and the catalogue item (by id or by code) - and
 * every safety check used to read whichever one it found first. An order typed
 * "Bristopen 500 mg" carrying the catalogue id of paracetamol was judged as
 * paracetamol by the allergy check, the controlled-drug flag, the paediatric
 * ceiling, the interaction check and the dispense DRUG check, so it was created
 * and signed for a penicillin-allergic patient.
 *
 * <p>The one rule every check that reads both inputs goes through: the typed
 * name AGREES with the item when it names it the way the catalogue resolution
 * and the dispense check read a name ({@link DispenseVerificationService#namesCatalogItem}:
 * the item's generic, brand or French name is the whole first part of the
 * text; also with the INN written the English, French or Spanish way,
 * {@link #spellingForm}), or when it carries a cited brand whose INN is the item's generic
 * ({@link DrugClassAllergy#withGenericNames}). Otherwise the two inputs
 * {@linkplain #contradicts contradict} each other: the prescription is refused
 * at creation, edit and signature, the dispense DRUG check fails, the CDS hooks
 * say so, and the allergy check never lets the item resolve a name it does not
 * name. Never one input hiding the other. Pure functions.
 */
public final class OrderedDrugIdentity {

    private OrderedDrugIdentity() {
    }

    /**
     * Whether the typed name and the catalogue item name different drugs. A
     * blank name or no item contradicts nothing: there is only one input.
     */
    public static boolean contradicts(String typedName, MedicationCatalogItem item) {
        if (item == null || typedName == null || typedName.isBlank()) {
            return false;
        }
        return !agrees(typedName, item);
    }

    /** Whether the typed name names this catalogue item (see the class comment). */
    public static boolean agrees(String typedName, MedicationCatalogItem item) {
        if (item == null || typedName == null || typedName.isBlank()) {
            return false;
        }
        if (namesAsWritten(typedName, item)) {
            return true;
        }
        // Third review of #1819: « Sulfaméthoxazole et triméthoprime » names the item « Sulfaméthoxazole/
        // triméthoprime »: a word that joins two ingredients is read as the slash is.
        String joinedBySlashes = JOINED_BY_A_WORD.matcher(typedName).replaceAll("/");
        return !joinedBySlashes.equals(typedName) && namesAsWritten(joinedBySlashes, item);
    }

    /** « et », « and », « y » between two words. Linear: one bounded look on each side, no repetition. */
    private static final java.util.regex.Pattern JOINED_BY_A_WORD = java.util.regex.Pattern.compile(
        "(?<=\\p{L}) (?:et|and|y) (?=\\p{L})",
        java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);

    private static boolean namesAsWritten(String typedName, MedicationCatalogItem item) {
        if (DispenseVerificationService.namesCatalogItem(typedName, item)) {
            return true;
        }
        String typed = spellingForm(typedName);
        return namesBySpelling(typed, item.getGenericName())
            || namesBySpelling(typed, item.getBrandName())
            || namesBySpelling(typed, item.getNameFr())
            || brandNamesGeneric(typedName, item.getGenericName());
    }

    /**
     * The typed name reaches this item through a cited brand and no name of the item's own: the
     * brand's INN is the item's, and nothing says its strength is. "Efferalgan" on a Paracétamol
     * 500 mg item: two tablets are not read as 1000 mg (QA D1462).
     */
    public static boolean namesOnlyThroughCitedBrand(String typedName, MedicationCatalogItem item) {
        return agrees(typedName, item)
            && !DispenseVerificationService.namesCatalogItem(typedName, item)
            && brandNamesGeneric(typedName, item.getGenericName());
    }

    private static final Set<String> NOT_AN_INGREDIENT = Set.of(
        "et", "and", "y", "acide", "acid", "acido", "mg", "g", "mcg", "ug", "ml", "l", "ui", "iu");

    /**
     * QA D1492: the free-text order names a cited brand, and this lot's generic is exactly that brand's drug, so the
     * lot may be dispensed against it. Stricter than {@link #agrees}, whose reading only says two inputs do not
     * contradict each other: Augmentin is not filled from amoxicillin alone, Clamoxyl not from a combination, Ospen
     * (penicillin V) not from penicillin G, Extencilline (benzathine) not from benzylpenicillin. Anything unread is
     * refused, as it is today.
     */
    public static boolean citedBrandIsThisDrug(String typedName, MedicationCatalogItem item) {
        if (item == null || typedName == null || typedName.contains("+")
                || com.example.hms.cdshooks.rules.ParacetamolIdentity.isCombinationName(typedName)) {
            return false;
        }
        Set<String> lot = ingredientsOf(item.getGenericName());
        return DrugClassAllergy.drugsOfCitedBrands(typedName).contains(lot);
    }

    /**
     * A generic name read as its ingredients, whatever joins them and whichever language spells them; strengths are
     * dropped. "Amoxicilline 500 mg + Acide clavulanique 125 mg" and "Amoxicillin/clavulanic acid" read alike.
     */
    static Set<String> ingredientsOf(String genericName) {
        return ingredientsOf(genericName, false);
    }

    /**
     * QA R117-RT-G (review of #1819): whether the typed name lists exactly the ingredients of this item, no more
     * and no fewer. {@link #agrees} only says the two do not contradict each other: « Amoxicilline/acide
     * clavulanique 500 mg » agrees with the plain Amoxicilline item, and « Paracétamol/codéine » with the
     * Paracétamol one, because the item's name is the first part of each.
     *
     * <p>The words the name writes before its strength, less the words for a form, are those of one of the
     * item's own names read the same way; or the name cites a brand whose drug is the item's. Anything else is
     * not known to be the same medicine, and is not: a word this does not know (« enfant », a second ingredient)
     * is never set aside.
     *
     * <p>Review of #1819: an ingredient is written after the strength too (« Amoxicilline 500 mg gélule + acide
     * clavulanique », « Paracétamol 500 mg + codéine »). Whatever follows a joining sign or word after the
     * strength (+, /, et, and, y, avec) is read as the words before it are: a further ingredient, or a word
     * not known, and neither is the item's.
     */
    public static boolean namesTheSameIngredients(String typedName, MedicationCatalogItem item) {
        if (item == null || typedName == null || typedName.isBlank()) {
            return false;
        }
        Set<String> typed = wordsBeforeTheStrength(typedName);
        if (typed.isEmpty()) {
            return false;
        }
        for (String own : new String[] {item.getGenericName(), item.getBrandName(), item.getNameFr()}) {
            if (typed.equals(wordsBeforeTheStrength(own))) {
                return true;
            }
        }
        return citedBrandIsThisDrug(typedName, item) && wordsJoinedAfterTheStrength(typedName).isEmpty();
    }

    private static final Set<String> JOINING_WORDS = Set.of("et", "and", "y", "avec", "with", "con");
    /** What a concentration is per, after a slash: no ingredient. */
    private static final Set<String> MEASURES = Set.of("ml", "l", "cl", "g", "kg", "mg", "dose", "h", "j", "jour",
        "bouffee", "bouffees", "puff", "puffs", "flacon", "unite");
    /**
     * Third review of #1819: words that describe who or what a product is for, and words of a dosing or of what
     * comes with the product, written in a name. Neither an ingredient nor a contradiction: « Paracétamol enfant
     * 250 mg », « Ceftriaxone 1 g + solvant », « 500 mg matin et soir ». (« LP », « retard » are another product,
     * and are not here.)
     */
    private static final Set<String> NOT_OF_THE_MEDICINE = Set.of(
        "enfant", "enfants", "adulte", "adultes", "nourrisson", "nourrissons", "effervescent", "effervescents",
        "effervescente", "effervescentes", "secable", "secables", "generique", "generiques",
        "solvant", "solvent", "disolvente", "diluant", "matin", "midi", "soir", "nuit", "coucher",
        "morning", "noon", "evening", "night", "manana", "tarde", "noche",
        // Fifth review of #1819: the double strength. (The way a medicine is given, « IV », « IM », is a word
        // for its form: OrderedProductForm.)
        "forte", "fort",
        // What a tablet is coated with or how it is taken apart says nothing of the medicine.
        "pellicule", "pellicules", "pelliculee", "pelliculees", "dispersible", "dispersibles");

    /** The ingredient words a name writes before its first number, the words for a form left out. */
    private static Set<String> wordsBeforeTheStrength(String name) {
        if (name == null) {
            return Set.of();
        }
        String text = ProductStrength.withoutItsPack(name);
        int digit = 0;
        while (digit < text.length() && !Character.isDigit(text.charAt(digit))) {
            digit++;
        }
        Set<String> words = new java.util.HashSet<>(ingredientsOf(text.substring(0, digit), true));
        words.addAll(wordsJoinedAfterTheStrength(text.substring(digit)));
        return words;
    }

    /**
     * The words a text writes after the first joining sign or word that follows its strength; empty when it
     * writes none there. A slash before a number or a measure (« /5 ml », « /dose ») is what the strength is per,
     * and joins no ingredient; after a plus or a joining word, every word to the end is read. Read once, with no
     * pattern.
     */
    private static Set<String> wordsJoinedAfterTheStrength(String name) {
        if (name == null) {
            return Set.of();
        }
        String text = DrugClassAllergy.normalize(ProductStrength.withoutItsPack(name));
        int from = 0;
        while (from < text.length() && !Character.isDigit(text.charAt(from))) {
            from++;
        }
        Set<String> joined = new java.util.HashSet<>();
        // 0: nothing joins what follows; 1: a slash does, until a number or a measure; 2: a plus or a word does.
        int join = 0;
        int i = from;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                if (c == '+') {
                    join = 2;
                } else if (c == '/' && join != 2) {
                    join = 1;
                }
                i++;
                continue;
            }
            int end = i;
            while (end < text.length() && Character.isLetterOrDigit(text.charAt(end))) {
                end++;
            }
            String word = text.substring(i, end);
            i = end;
            boolean amount = word.chars().anyMatch(Character::isDigit) || MEASURES.contains(word);
            if (JOINING_WORDS.contains(word)) {
                join = 2;
            } else if (amount && join == 1) {
                join = 0;
            } else if (!amount && join != 0) {
                joined.addAll(ingredientsOf(word, true));
            }
        }
        return joined;
    }

    /** Units an amount is written in. */
    private static final Set<String> UNITS = Set.of("mg", "g", "kg", "mcg", "ug", "\u00b5g", "\u03bcg", "ui", "iu",
        "mui", "meq", "mmol", "ml", "cl", "l");
    /** Words that only tie other words together, and name nothing. */
    private static final Set<String> TIES = Set.of("et", "and", "y", "de", "du", "des", "pour", "par", "en", "a",
        "acide", "acid", "acido");

    /**
     * Tenth review of #1819, the rule for a pick kept through a name edit: EVERY word of the edited name is
     * accounted for, or the pick is refused in sight. Nine rounds showed that no list of harmless words is
     * right word by word (« forte » over the 480 mg item beside the 960 mg one, « pelliculé » over a syrup), so
     * none is used here. A word is accounted for when it is:
     *
     * <ul>
     *   <li>a word of the item's own generic, brand or French name or of its recorded form, as written or in
     *       the spelling form the medicine is compared in;</li>
     *   <li>one of the item's own strength figures or units;</li>
     *   <li>a number or a unit, when the strength comparison read the name's strength in full
     *       ({@code strengthRead}: the item's own, or a contradiction the alert shows);</li>
     *   <li>a word that only ties others together;</li>
     *   <li>a word for a form that is a form of the item ({@link OrderedProductForm#formWordAgrees}).</li>
     * </ul>
     *
     * A word that describes or qualifies (forte, pelliculé, enfant, LP, matin) is accounted for only as a word
     * of the item's own names or form. Read once, with no pattern.
     */
    public static boolean everyWordIsOfThePick(String typedName, MedicationCatalogItem item, boolean strengthRead) {
        if (typedName == null || item == null) {
            return false;
        }
        String text = DrugClassAllergy.normalize(typedName);
        Set<String> own = wordsOf(item.getGenericName(), item.getBrandName(), item.getNameFr(), item.getForm());
        Set<String> ownSpelled = new java.util.HashSet<>();
        for (String word : own) {
            ownSpelled.addAll(ingredientsOf(word, false));
        }
        Set<String> figures = wordsOf(item.getStrength(), item.getStrengthUnit());
        int i = 0;
        while (i < text.length()) {
            if (!Character.isLetterOrDigit(text.charAt(i))) {
                i++;
                continue;
            }
            int end = i;
            while (end < text.length() && Character.isLetterOrDigit(text.charAt(end))) {
                end++;
            }
            String word = text.substring(i, end);
            i = end;
            if (figures.contains(word) || TIES.contains(word) || own.contains(word)) {
                continue;
            }
            boolean ofAStrength = word.chars().allMatch(Character::isDigit) || UNITS.contains(word);
            if (ofAStrength) {
                if (strengthRead) {
                    continue;
                }
                return false;
            }
            Set<String> spelled = ingredientsOf(word, false);
            if (!spelled.isEmpty() && ownSpelled.containsAll(spelled)) {
                continue;
            }
            if (!OrderedProductForm.formWordAgrees(word, item)) {
                return false;
            }
        }
        return true;
    }

    /**
     * A unit written in the name that is no part of the strength read in it (« 500 mg par mL », « 500 mg
     * (mcg) »): it says something of the amount that the comparison did not read, so it is not the pick's. A
     * word of the item's own names is its name (« L-thyroxine »), not a unit. Asked of the pick only: an item
     * beside it is judged by its words alone, as it was.
     */
    public static boolean aUnitStandsOutsideTheStrength(String typedName, MedicationCatalogItem item) {
        if (typedName == null || item == null) {
            return false;
        }
        Set<String> own = wordsOf(item.getGenericName(), item.getBrandName(), item.getNameFr(), item.getForm());
        String rest = ProductStrength.withoutItsStrength(typedName);
        if (rest.indexOf('%') >= 0) {
            return true;
        }
        for (String word : wordsOf(rest)) {
            if (UNITS.contains(word) && !own.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Eleventh review of #1819: a word for a form that the name writes, that is no word of the pick's own names
     * or form, and that IS a word of another item the name matches (« IV » over « Injectable SC » beside
     * « Injectable IV », « crème » over « Pommade » beside « Crème »). A loose form word may fit the pick's kind
     * of product, and it names the other item: the pick is not kept on it.
     */
    public static boolean aFormWordIsAnotherItemsOwn(String typedName, MedicationCatalogItem picked,
                                                     java.util.Collection<MedicationCatalogItem> others) {
        if (typedName == null || picked == null || others == null || others.isEmpty()) {
            return false;
        }
        Set<String> own = wordsOf(picked.getGenericName(), picked.getBrandName(), picked.getNameFr(), picked.getForm());
        for (String word : wordsOf(typedName)) {
            if (!OrderedProductForm.isFormWord(word) || own.contains(word)) {
                continue;
            }
            for (MedicationCatalogItem other : others) {
                if (wordsOf(other.getGenericName(), other.getBrandName(), other.getNameFr(), other.getForm())
                        .contains(word)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<String> wordsOf(String... texts) {
        Set<String> words = new java.util.HashSet<>();
        for (String text : texts) {
            for (String word : DrugClassAllergy.normalize(text).split("[^\\p{L}\\p{N}]+")) {
                if (!word.isEmpty()) {
                    words.add(word);
                }
            }
        }
        return words;
    }

    private static Set<String> ingredientsOf(String genericName, boolean lessFormWords) {
        String generic = DrugClassAllergy.normalize(genericName);
        Set<String> ingredients = new java.util.HashSet<>();
        for (String word : generic.split("[\\s+,/()\\-]+")) {
            if (word.isEmpty() || word.chars().anyMatch(Character::isDigit) || NOT_AN_INGREDIENT.contains(word)
                    || (lessFormWords && (OrderedProductForm.isFormWord(word) || NOT_OF_THE_MEDICINE.contains(word)))) {
                continue;
            }
            String spelled = spellingOfWord(word).replace("th", "t");
            ingredients.add(spelled.endsWith("iqu") ? spelled.substring(0, spelled.length() - 3) + "ic" : spelled);
        }
        return ingredients;
    }

    /**
     * The catalogue name, in its spelling form, is the whole first part of the
     * typed name's spelling form, ending on a word boundary - the
     * {@code namesCatalogItem} rule, read through {@link #spellingForm}.
     */
    private static boolean namesBySpelling(String typedSpelling, String catalogName) {
        String name = spellingForm(catalogName);
        if (name.isEmpty() || !typedSpelling.startsWith(name)) {
            return false;
        }
        if (typedSpelling.length() == name.length()) {
            return true;
        }
        char next = typedSpelling.charAt(name.length());
        return next == ' ' || next == ',' || next == '(' || next == '/';
    }

    /**
     * The same INN written the English, French or Spanish way reads alike:
     * "Amoxicillin", "Amoxicilline" and "Amoxicilina" (also "amoxycillin"),
     * "Sulphamethoxazole" and "Sulfaméthoxazole", "Ibuprofène" and
     * "Ibuprofeno". Per word, accent- and case-free: "ph" is read "f", "y" is
     * read "i", a doubled letter is read once, and a final e, a or o of a word
     * longer than four letters is dropped. Spelling only: two different INNs
     * (chlorpromazine and chlorpropamide, prednisone and prednisolone) stay
     * apart.
     */
    public static String spellingForm(String value) {
        String folded = DrugClassAllergy.normalize(value).replaceAll("\\s+", " ");
        if (folded.isEmpty()) {
            return folded;
        }
        StringBuilder out = new StringBuilder();
        for (String word : folded.split(" ")) {
            if (!out.isEmpty()) {
                out.append(' ');
            }
            out.append(spellingOfWord(word));
        }
        return out.toString();
    }

    private static String spellingOfWord(String word) {
        String w = word.replace("ph", "f").replace('y', 'i');
        StringBuilder once = new StringBuilder(w.length());
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (i == 0 || c != w.charAt(i - 1) || !Character.isLetter(c)) {
                once.append(c);
            }
        }
        int last = once.length() - 1;
        if (once.length() > 4 && "aeo".indexOf(once.charAt(last)) >= 0 && Character.isLetter(once.charAt(last - 1))) {
            once.setLength(last);
        }
        return once.toString();
    }

    /**
     * A cited brand ("Clamoxyl 500") whose INN list holds the item's generic
     * ("amoxicilline"): the generic's first word is one of the INN words the
     * brand adds, and the generic's ingredients are exactly one of the brand's
     * drugs (QA D1554: Augmentin does not name the Amoxicilline item).
     */
    private static boolean brandNamesGeneric(String typedName, String genericName) {
        // "Efferalgan codéine" is not the Paracétamol item, and plain "Efferalgan" is not the
        // "Paracétamol + codéine" one: the brand's INN list says nothing of the second drug.
        if (com.example.hms.cdshooks.rules.ParacetamolIdentity.isCombinationName(typedName)
                || com.example.hms.cdshooks.rules.ParacetamolIdentity.isCombinationName(genericName)) {
            return false;
        }
        String typed = DrugClassAllergy.normalize(typedName);
        String expanded = DrugClassAllergy.withGenericNames(typedName);
        if (expanded.length() <= typed.length()) {
            return false;
        }
        String generic = DrugClassAllergy.normalize(genericName);
        if (generic.isEmpty()) {
            return false;
        }
        String firstWord = generic.split("[\\s+,/()]+", 2)[0];
        if (firstWord.isEmpty()) {
            return false;
        }
        if (!Arrays.asList(expanded.substring(typed.length()).trim().split("\\s+")).contains(firstWord)) {
            return false;
        }
        // QA D1554 (round 43): the first word is not the drug. "Augmentin 500 mg" sent with the
        // Amoxicilline item's id agreed on "amoxicilline", so it was created, signed and filled
        // from an amoxicillin lot - the clavulanate the prescriber ordered was never given. The
        // item must BE one of the brand's drugs, ingredient for ingredient: the D1492 reading the
        // pharmacy already applies to a free-text brand (citedBrandIsThisDrug), so a
        // combination brand never names an item that lacks one of its ingredients.
        return DrugClassAllergy.drugsOfCitedBrands(typedName).contains(ingredientsOf(genericName));
    }
}
