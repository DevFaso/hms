package com.example.hms.architecture;

import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ending somebody's role at a hospital switches the role assignment off and leaves the staff record and the account
 * as they were. A query that reads « the active staff of a hospital » (who is told of an event, who is offered for
 * new work, who is counted) therefore has to look at the assignment as well; one that does not keeps answering with
 * people whose role there is over.
 *
 * <ol>
 *   <li>Every {@link StaffRepository} query that filters on an active staff record also requires a role that is
 *       switched on ({@link StaffRepository#ROLE_NOT_ENDED_JPQL}, {@link StaffRepository#HOLDS_ROLE_NOW_JPQL}, or
 *       its own test of the assignment), or is listed in {@link #STAFF_QUERIES_NOT_PICKING_PEOPLE} with the
 *       reason.</li>
 *   <li>Every {@link UserRoleHospitalAssignmentRepository} query that returns accounts or usernames requires an
 *       assignment that is switched on, or is listed in {@link #ASSIGNMENT_QUERIES_NOT_PICKING_PEOPLE}.</li>
 * </ol>
 *
 * A new query fails here until it checks the role or somebody writes down why it need not.
 */
@DisplayName("A query that picks the active staff of a hospital requires a current role there")
class CurrentRoleRecipientQueryGuardTest {

    private static final Pattern ACTIVE_STAFF_ROW = Pattern.compile("\\bs\\.active\\s*=\\s*true\\b");
    /** {@code a.active = true}, {@code held.active = true}, {@code s.assignment.active = true}. */
    private static final Pattern ROLE_SWITCHED_ON =
        Pattern.compile("\\b(?:assignment|asg|a|held)\\.active\\s*=\\s*true\\b");
    private static final Pattern ASSIGNMENT_SWITCHED_ON = Pattern.compile("\\b\\w+\\.active\\s*=\\s*true\\b");
    /** The account, or a column of it, in the select list. */
    private static final Pattern SELECTS_ACCOUNT = Pattern.compile("^\\s*select\\b[^;]*?\\b\\w+\\.user\\b");

    /** Queries on active staff records that pick nobody to tell and nobody to give work to. */
    private static final Map<String, String> STAFF_QUERIES_NOT_PICKING_PEOPLE = Map.of(
        "findByHospitalIdAndLicenseExpiringBefore",
        "lists licences about to expire to the hospital's administrators; the people listed are not its readers",
        "findAllWithLicenseExpiringBefore",
        "the nightly licence sweep: the hospital's administrators are read through findActiveUsernamesByHospitalAndRole");

    /** Queries returning accounts that are not a choice of who is told or who may act. */
    private static final Map<String, String> ASSIGNMENT_QUERIES_NOT_PICKING_PEOPLE = Map.of(
        "findUserIdsByIdIn", "the owner of each assignment in a list of ids, whatever its state");

    @Test
    void everyActiveStaffQueryRequiresACurrentRole() {
        List<Method> onActiveStaff = queriesOf(StaffRepository.class).stream()
            .filter(method -> ACTIVE_STAFF_ROW.matcher(jpql(method)).find())
            .toList();
        // The scan sees the queries this rule was written for.
        assertThat(onActiveStaff).extracting(Method::getName).contains(
            "findActiveUsernamesByHospitalAndRole", "findActiveUsernamesByHospitalDepartmentAndRole",
            "findActiveByHospitalAndRoleAndIdentifierCandidates", "findByHospitalIdAndActiveTrueExcludingDeletedUsers",
            "findActiveProvidersByHospitalAndDepartmentInStoredOrder", "findDepartmentIdsWithActiveProviders",
            "findLabStaffByHospitalIdInStoredOrder", "countActiveByHospitalId");
        for (Method method : onActiveStaff) {
            if (STAFF_QUERIES_NOT_PICKING_PEOPLE.containsKey(method.getName())) {
                continue;
            }
            assertThat(ROLE_SWITCHED_ON.matcher(jpql(method)).find())
                .as("StaffRepository.%s reads active staff: it must require a role that is switched on "
                    + "(StaffRepository.ROLE_NOT_ENDED_JPQL or HOLDS_ROLE_NOW_JPQL), or be listed here with the "
                    + "reason it picks nobody", method.getName())
                .isTrue();
        }
    }

    @Test
    void everyQueryReturningAccountsByRoleRequiresACurrentRole() {
        List<Method> returningAccounts = queriesOf(UserRoleHospitalAssignmentRepository.class).stream()
            .filter(method -> !method.getAnnotation(Query.class).nativeQuery())
            .filter(method -> SELECTS_ACCOUNT.matcher(selectList(method)).find())
            .toList();
        assertThat(returningAccounts).extracting(Method::getName).contains(
            "findLiveUsersAtHospitalWithRoleCodes", "findHospitalAdminUsernamesAt", "findLiveStaffUsersAtHospital");
        for (Method method : returningAccounts) {
            if (ASSIGNMENT_QUERIES_NOT_PICKING_PEOPLE.containsKey(method.getName())) {
                continue;
            }
            assertThat(ASSIGNMENT_SWITCHED_ON.matcher(jpql(method)).find())
                .as("UserRoleHospitalAssignmentRepository.%s returns accounts: it must require an assignment "
                    + "that is switched on, or be listed here with the reason", method.getName())
                .isTrue();
        }
    }

    @Test
    void theListedExceptionsStillExist() {
        assertThat(queriesOf(StaffRepository.class)).extracting(Method::getName)
            .containsAll(STAFF_QUERIES_NOT_PICKING_PEOPLE.keySet());
        assertThat(queriesOf(UserRoleHospitalAssignmentRepository.class)).extracting(Method::getName)
            .containsAll(ASSIGNMENT_QUERIES_NOT_PICKING_PEOPLE.keySet());
    }

    private static List<Method> queriesOf(Class<?> repository) {
        return Arrays.stream(repository.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(Query.class))
            .toList();
    }

    /** The query in one case and on one line, so a pattern reads it whatever its layout. */
    private static String jpql(Method method) {
        return method.getAnnotation(Query.class).value().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static String selectList(Method method) {
        String query = jpql(method);
        int from = query.indexOf(" from ");
        return from < 0 ? query : query.substring(0, from);
    }
}
