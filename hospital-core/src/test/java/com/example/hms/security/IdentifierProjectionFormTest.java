package com.example.hms.security;

import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.TenantExportRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The eight repository projections that read (and do not compare) a column the identifier-encryption
 * work will encrypt, each held to the projection form {@code EncryptedIdentifierConverterTest} shows to
 * return the plain value.
 *
 * <p>Hibernate applies an attribute converter to a selected path in JPQL, whatever the result is put
 * into: a constructor expression, a scalar, an {@code Object[]}, an interface. It applies none to a
 * native query, which returns the stored text. So these eight keep working once their columns are
 * encrypted for as long as they stay JPQL selects of entity paths; one rewritten as a native query, or
 * as a function over the column, would hand out ciphertext, and fails here first.
 */
@DisplayName("The eight identifier projections stay in a form the converter applies to")
class IdentifierProjectionFormTest {

    private enum Form { CONSTRUCTOR, SCALAR, ARRAY, INTERFACE }

    private record Projection(Class<?> repository, String method, Form form, List<String> identifierPaths) {
    }

    private static final List<Projection> JPQL_PROJECTIONS = List.of(
        new Projection(PatientHospitalRegistrationRepository.class, "findDeskRowsByHospitalId", Form.CONSTRUCTOR,
            List.of("p.firstName", "p.middleName", "p.lastName", "p.email", "p.phoneNumberPrimary")),
        new Projection(PatientHospitalRegistrationRepository.class, "findActiveNamesForHospital", Form.CONSTRUCTOR,
            List.of("p.firstName", "p.middleName", "p.lastName", "r.patientFullName")),
        new Projection(PatientRepository.class, "findMrnForHospital", Form.SCALAR, List.of("r.mrn")),
        new Projection(TenantExportRepository.class, "exportPatients", Form.ARRAY,
            List.of("p.firstName", "p.lastName", "p.phoneNumberPrimary", "p.email", "p.city")),
        new Projection(TenantExportRepository.class, "exportStaff", Form.ARRAY,
            List.of("s.user.firstName", "s.user.lastName", "s.user.email")),
        new Projection(UserRepository.class, "findClinicalActorNames", Form.INTERFACE,
            List.of("u.firstName AS firstName", "u.lastName AS lastName")),
        new Projection(UserRepository.class, "findStaffActorNamesAtHospital", Form.INTERFACE,
            List.of("u.firstName AS firstName", "u.lastName AS lastName")));

    private static Method method(Class<?> repository, String name) {
        List<Method> found = Arrays.stream(repository.getDeclaredMethods())
            .filter(candidate -> candidate.getName().equals(name)).toList();
        assertThat(found).as(repository.getSimpleName() + "." + name + " exists once").hasSize(1);
        return found.get(0);
    }

    private static String selectClause(String jpql) {
        String flat = jpql.replaceAll("\\s+", " ").trim();
        int from = flat.toUpperCase(Locale.ROOT).indexOf(" FROM ");
        assertThat(from).as("the query has a FROM").isPositive();
        return flat.substring(0, from);
    }

    @Test
    @DisplayName("the seven @Query projections are JPQL selects of the identifier paths themselves")
    void theQueryProjectionsAreJpqlPathSelects() {
        for (Projection projection : JPQL_PROJECTIONS) {
            String name = projection.repository().getSimpleName() + "." + projection.method();
            Method method = method(projection.repository(), projection.method());
            Query query = method.getAnnotation(Query.class);
            assertThat(query).as(name + " is a @Query").isNotNull();
            assertThat(query.nativeQuery()).as(name + " is JPQL: a native query returns the stored text").isFalse();

            String select = selectClause(query.value());
            assertThat(select.toUpperCase(Locale.ROOT)).as(name + " starts with SELECT").startsWith("SELECT");
            for (String path : projection.identifierPaths()) {
                assertThat(select).as(name + " selects " + path).contains(path);
            }
            assertThat(select).as(name + " selects the columns, not a function of them")
                .doesNotContainIgnoringCase("CONCAT(").doesNotContainIgnoringCase("LOWER(")
                .doesNotContainIgnoringCase("UPPER(").doesNotContainIgnoringCase("SUBSTRING(")
                .doesNotContainIgnoringCase("TRIM(").doesNotContainIgnoringCase("COALESCE(");
            boolean constructor = select.toUpperCase(Locale.ROOT).startsWith("SELECT NEW ");
            assertThat(constructor).as(name + " form").isEqualTo(projection.form() == Form.CONSTRUCTOR);
        }
    }

    @Test
    @DisplayName("the assignment summary reads the user's e-mail from the loaded entity")
    void theOpenProjectionReadsTheEntity() throws NoSuchMethodException {
        Method getter = UserRoleHospitalAssignmentRepository.AssignmentSummary.class.getMethod("getUserEmail");
        Value expression = getter.getAnnotation(Value.class);
        assertThat(expression).as("an open projection: the expression is evaluated on the entity").isNotNull();
        assertThat(expression.value()).isEqualTo("#{target.user.email}");
    }
}
