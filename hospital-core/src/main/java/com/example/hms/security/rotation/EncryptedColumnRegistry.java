package com.example.hms.security.rotation;

import com.example.hms.model.converter.SealedJsonListConverter;
import com.example.hms.model.converter.SealedIdentifierJsonListConverter;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.EncryptedStringConverter;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import jakarta.persistence.EntityManagerFactory;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.metamodel.mapping.AttributeMapping;
import org.hibernate.metamodel.mapping.BasicValuedModelPart;
import org.hibernate.metamodel.mapping.EmbeddableValuedModelPart;
import org.hibernate.metamodel.mapping.EntityIdentifierMapping;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.type.descriptor.converter.spi.BasicValueConverter;
import org.hibernate.type.descriptor.converter.spi.JpaAttributeConverter;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Every column that holds key-ring ciphertext.
 *
 * <p>Read from the entity mappings, so a field that gains
 * {@code @Convert(converter = EncryptedStringConverter.class)} (or a subclass
 * of it such as {@code EncryptedIdentifierConverter}, or the sealed JSON or
 * TOTP converter) is covered with no list to update. The few tables
 * the application writes by SQL only are listed in {@link #SQL_ONLY};
 * {@code EncryptionCallSiteGuardTest} holds that list to the code.
 *
 * <p>A mapping this cannot express (a composite key, a quoted identifier) is
 * not dropped silently: it is kept in {@link #unsupported()}, which the status
 * endpoint and the health details show.
 */
@Component
@Slf4j
public class EncryptedColumnRegistry {

    /** Encrypted columns of tables with no entity. */
    static final List<EncryptedColumn> SQL_ONLY = List.of(
        new EncryptedColumn(EncryptedColumn.Family.FIELD, "security.mobile_push_devices", "installation_id",
            "token_ciphertext", EncryptedColumn.Shape.TEXT, null));

    private final EntityManagerFactory entityManagerFactory;

    /** What one reading of the mappings found: both lists immutable, published together. */
    private record Discovery(List<EncryptedColumn> columns, List<EncryptedColumn> identifiers, List<String> unsupported) {
    }

    private final AtomicReference<Discovery> discovery = new AtomicReference<>();

    public EncryptedColumnRegistry(EntityManagerFactory entityManagerFactory) {
        this.entityManagerFactory = entityManagerFactory;
    }

    /** Every encrypted column, in a stable order. */
    public List<EncryptedColumn> columns() {
        return discovered().columns();
    }

    /** {@code Entity.attribute} of each encrypted attribute that could not be turned into a column. */
    public List<String> unsupported() {
        return discovered().unsupported();
    }

    public List<EncryptedColumn> identifiers() {
        return discovered().identifiers();
    }

    private Discovery discovered() {
        Discovery known = discovery.get();
        if (known == null) {
            // Two first callers may both read the mappings; they find the same thing.
            known = discover();
            discovery.set(known);
        }
        return known;
    }

    private Discovery discover() {
        Map<String, EncryptedColumn> found = new LinkedHashMap<>();
        Set<String> skipped = new TreeSet<>();
        Set<String> identifiers = new TreeSet<>();
        SessionFactoryImplementor factory = entityManagerFactory.unwrap(SessionFactoryImplementor.class);
        factory.getMappingMetamodel().forEachEntityDescriptor(entity -> collect(entity, found, skipped, identifiers));
        for (EncryptedColumn column : SQL_ONLY) {
            found.putIfAbsent(key(column), column);
        }
        List<EncryptedColumn> all = new ArrayList<>(found.values());
        all.sort(Comparator.comparing(EncryptedColumn::label));
        if (!skipped.isEmpty()) {
            log.warn("Encrypted attributes outside the rotation registry: {}", skipped);
        }
        return new Discovery(List.copyOf(all), all.stream().filter(c -> identifiers.contains(key(c))).toList(), List.copyOf(skipped));
    }

    private static String key(EncryptedColumn column) {
        return column.label().toLowerCase(java.util.Locale.ROOT);
    }

    private static void collect(EntityPersister entity, Map<String, EncryptedColumn> found, Set<String> skipped, Set<String> identifiers) {
        EntityIdentifierMapping id = entity.getIdentifierMapping();
        String idColumn = id instanceof BasicValuedModelPart basicId ? basicId.getSelectionExpression() : null;
        String entityName = simpleName(entity.getEntityName());
        entity.forEachAttributeMapping(attribute ->
            collectAttribute(entityName, idColumn, attribute.getAttributeName(), attribute, found, skipped, identifiers));
    }

    private static void collectAttribute(String entityName, String idColumn, String path, AttributeMapping attribute,
                                         Map<String, EncryptedColumn> found, Set<String> skipped, Set<String> identifiers) {
        if (attribute instanceof org.hibernate.metamodel.mapping.PluralAttributeMapping plural
                && plural.getElementDescriptor() instanceof EmbeddableValuedModelPart element) {
            // Collection rows need their own stable key; the owning plan id is not unique per element.
            String[] rowKey = new String[1];
            element.getEmbeddableTypeDescriptor().forEachAttributeMapping(nested -> {
                if (nested.getAttributeName().equals("encryptionRowId") && nested instanceof BasicValuedModelPart basic) {
                    rowKey[0] = basic.getSelectionExpression();
                }
            });
            if (rowKey[0] != null) {
                element.getEmbeddableTypeDescriptor().forEachAttributeMapping(nested ->
                    collectAttribute(entityName, rowKey[0], path + "." + nested.getAttributeName(), nested, found, skipped, identifiers));
            }
            return;
        }
        if (attribute instanceof EmbeddableValuedModelPart embedded) {
            embedded.getEmbeddableTypeDescriptor().forEachAttributeMapping(nested ->
                collectAttribute(entityName, idColumn, path + "." + nested.getAttributeName(), nested, found,
                    skipped, identifiers));
            return;
        }
        if (!(attribute instanceof BasicValuedModelPart basic)) {
            return;
        }
        Class<?> converter = converterOf(basic);
        if (converter == null) {
            return;
        }
        EncryptedColumn.Family family;
        EncryptedColumn.Shape shape = EncryptedColumn.Shape.TEXT;
        // A subclass counts: EncryptedIdentifierConverter writes the same ciphertext, behind its switch.
        if (EncryptedStringConverter.class.isAssignableFrom(converter)) {
            family = EncryptedColumn.Family.FIELD;
        } else if (SealedJsonListConverter.class.isAssignableFrom(converter)) {
            family = EncryptedColumn.Family.FIELD;
            shape = EncryptedColumn.Shape.SEALED_JSON;
        } else if (TotpSecretEncryptor.class.equals(converter)) {
            family = EncryptedColumn.Family.TOTP;
        } else {
            return;
        }
        String table = basic.getContainingTableExpression();
        String column = basic.getSelectionExpression();
        if (!EncryptedColumn.plainIdentifiers(table, idColumn, column)) {
            skipped.add(entityName + "." + path + " [table=" + table + ", id=" + idColumn + ", column=" + column + "]");
            return;
        }
        EncryptedColumn candidate = new EncryptedColumn(family, table, idColumn, column, shape, entityName);
        found.putIfAbsent(key(candidate), candidate);
        if (EncryptedIdentifierConverter.class.isAssignableFrom(converter)
                || SealedIdentifierJsonListConverter.class.isAssignableFrom(converter)) {
            identifiers.add(key(candidate));
        }
    }

    private static Class<?> converterOf(BasicValuedModelPart basic) {
        BasicValueConverter<?, ?> converter = basic.getJdbcMapping().getValueConverter();
        if (converter instanceof JpaAttributeConverter<?, ?> jpa) {
            return jpa.getConverterJavaType().getJavaTypeClass();
        }
        return null;
    }

    private static String simpleName(String entityName) {
        int dot = entityName.lastIndexOf('.');
        return dot < 0 ? entityName : entityName.substring(dot + 1);
    }
}
