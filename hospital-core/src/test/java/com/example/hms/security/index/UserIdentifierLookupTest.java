package com.example.hms.security.index;

import com.example.hms.model.Hospital;
import com.example.hms.enums.MfaMethodType;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserMfaEnrollment;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserMfaEnrollmentRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.CustomUserDetails;
import com.example.hms.security.CustomUserDetailsService;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.index.UserIndexFixture.State;
import com.example.hms.service.support.AccountIdentifierLookup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The account lookups behind password reset, activation, the username reminder, uniqueness checks and
 * the directory, in each of the three states an environment can be in: no index key (today), an index
 * key with identifiers still readable, and identifiers encrypted. The answers are the same in all
 * three, except where a test says an indexed account is found by more spellings, or by less of a
 * fragment, than a readable one.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import({EncryptionKeyHolder.class, AccountIdentifierLookup.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Account lookups by e-mail address, phone number and name: no key, indexed, encrypted")
class UserIdentifierLookupTest {

    @Autowired private UserRepository users;
    @Autowired private StaffRepository staff;
    @Autowired private HospitalRepository hospitals;
    @Autowired private RoleRepository roles;
    @Autowired private UserRoleHospitalAssignmentRepository assignments;
    @Autowired private AccountIdentifierLookup accountLookup;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserMfaEnrollmentRepository enrollments;
    @Autowired private PlatformTransactionManager transactionManager;

    private UserIndexFixture fixture;
    private final List<Runnable> undo = new ArrayList<>();
    private String tag;

    @BeforeEach
    void setUp() {
        fixture = new UserIndexFixture(users, jdbc);
        tag = UUID.randomUUID().toString().substring(0, 8);
    }

    @AfterEach
    void tearDown() {
        HospitalContextHolder.clear();
        for (int i = undo.size() - 1; i >= 0; i--) {
            undo.get(i).run();
        }
        fixture.cleanUp();
    }

    private String mail(String local) {
        return local + "." + tag + "@lookup.test";
    }

    private Page<User> search(String name, String email) {
        String digits = name == null ? null : name.replaceAll("\\D", "");
        boolean phoneShaped = name != null && name.strip().matches("[+\\d][\\d\\s().-]*") && digits.length() >= 4;
        return users.searchUsers(name, phoneShaped ? digits : null, null, email, true, false, false, false,
            UserRepository.DIRECTORY_UNSCOPED, PageRequest.of(0, 50));
    }

    private List<UUID> ids(Page<User> page) {
        return page.getContent().stream().map(User::getId).filter(fixture.userIds()::contains).toList();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("an account is found by its e-mail address in any case, and only that account")
    void byEmail(State state) {
        fixture.enter(state);
        UUID awa = fixture.user("Awa", "Kaboré", "+22670101001", mail("awa"));
        fixture.user("Mariam", "Sawadogo", "+22670101002", mail("mariam"));

        assertThat(users.findByEmail(mail("AWA").toUpperCase())).map(User::getId).contains(awa);
        assertThat(users.findByEmail(mail("nobody"))).isEmpty();
        assertThat(users.existsByEmail(mail("Awa"))).isTrue();
        assertThat(users.existsByEmail(mail("nobody"))).isFalse();
        assertThat(users.findByEmailInIgnoreCase(List.of(mail("awa"), mail("nobody")))).extracting(User::getId)
            .containsExactly(awa);
        assertThat(users.findByEmailInIgnoreCase(List.of())).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("an account is found by its phone number as stored; an indexed one, however the number is written")
    void byPhone(State state) {
        fixture.enter(state);
        UUID awa = fixture.user("Awa", "Kaboré", "+22670102001", mail("awa"));

        assertThat(users.findByPhoneNumber("+22670102001")).map(User::getId).contains(awa);
        assertThat(users.existsByPhoneNumber("+22670102001")).isTrue();
        assertThat(users.findByPhoneNumber("+22670109999")).isEmpty();
        assertThat(users.existsByPhoneNumber("+22670109999")).isFalse();
        if (state != State.NO_KEY) {
            assertThat(users.findByPhoneNumber("00226 70-10-20-01")).map(User::getId).contains(awa);
            assertThat(users.findByPhoneNumber("226 70 10 20 01")).map(User::getId).contains(awa);
        }
        assertThat(users.findByPhoneNumber("70 10 20 01")).as("as today: a national number is the text as stored")
            .isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("a national number names no country: it never finds the account of the same digits in another country")
    void aNationalNumberNamesNoCountry(State state) {
        fixture.enter(state);
        UUID burkinabe = fixture.user("Awa", "Kaboré", "+22676123456", mail("awa"));
        UUID other = fixture.user("Mariam", "Sawadogo", "+22670108002", mail("mariam"));
        // The forms a desk in a +223 country looks a new number up by: nobody holds +223 76 12 34 56.
        Set<String> forms = Set.of("+22376123456", "22376123456", "76123456");

        for (String form : forms) {
            assertThat(users.findByPhoneNumber(form)).as(form).isEmpty();
            assertThat(users.existsByPhoneNumber(form)).as(form).isFalse();
            assertThat(staff.findByUserPhoneNumber(form)).as(form).isEmpty();
            assertThat(users.findActiveByEmailOrPhone(form)).as(form).isEmpty();
            assertThat(users.findFirstByUsernameIgnoreCaseOrPhoneNumber("nobody-" + tag, form)).as(form).isEmpty();
        }
        assertThat(users.existsByPhoneNumberInAndIdNot(forms, other)).isFalse();
        // Written with its country, the number is its holder's.
        assertThat(users.findByPhoneNumber("+22676123456")).map(User::getId).contains(burkinabe);
        assertThat(users.existsByPhoneNumberInAndIdNot(Set.of("+22676123456", "76123456"), other)).isTrue();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("password reset and activation: the account a typed e-mail address, username or phone number names")
    void accountBehindATypedIdentifier(State state) {
        fixture.enter(state);
        UUID awa = fixture.user("awa." + tag, "Awa", "Kaboré", "+22670103001", mail("awa"));
        UUID phoneOnly = fixture.user("Issa", "Ouédraogo", "+22670103002", null);

        assertThat(accountLookup.find(mail("Awa"), "226")).map(User::getId).contains(awa);
        assertThat(accountLookup.find("AWA." + tag, "226")).map(User::getId).contains(awa);
        assertThat(accountLookup.find("70 10 30 01", "226")).map(User::getId).contains(awa);
        assertThat(accountLookup.find("+22670103002", "226")).map(User::getId).contains(phoneOnly);
        assertThat(accountLookup.find("70 10 39 99", "226")).isEmpty();
        assertThat(accountLookup.find(mail("nobody"), "226")).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the username reminder: a live account by e-mail address or phone number, never a deleted one")
    void liveAccountByEmailOrPhone(State state) {
        fixture.enter(state);
        UUID awa = fixture.user("Awa", "Kaboré", "+22670104001", mail("awa"));
        UUID gone = fixture.user("Mariam", "Sawadogo", "+22670104002", mail("mariam"));
        User deleted = users.findById(gone).orElseThrow();
        deleted.setDeleted(true);
        users.saveAndFlush(deleted);

        assertThat(users.findActiveByEmailOrPhone(mail("AWA"))).map(User::getId).contains(awa);
        assertThat(users.findActiveByEmailOrPhone("+22670104001")).map(User::getId).contains(awa);
        assertThat(users.findActiveByEmailOrPhone(mail("mariam"))).isEmpty();
        assertThat(users.findActiveByEmailOrPhone("+22670104002")).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the signed-in name resolves to its account: by username first, then e-mail address or phone number")
    void accountOfAPrincipalName(State state) {
        fixture.enter(state);
        UUID awa = fixture.user("awa." + tag, "Awa", "Kaboré", "+22670105001", mail("awa"));
        // Another account whose USERNAME is the first one's e-mail address.
        UUID squatter = fixture.user(mail("awa"), "Mariam", "Sawadogo", "+22670105002", mail("mariam"));
        fixture.user("Issa", "Ouédraogo", null, null);

        assertThat(users.findFirstByUsernameIgnoreCaseOrEmailIgnoreCaseOrPhoneNumber(
            "AWA." + tag, "AWA." + tag, "AWA." + tag)).map(User::getId).contains(awa);
        assertThat(users.findFirstByUsernameIgnoreCaseOrEmailIgnoreCaseOrPhoneNumber(
            mail("awa"), mail("awa"), mail("awa"))).as("the account whose username it is comes first")
            .map(User::getId).contains(squatter);
        assertThat(users.findFirstByUsernameIgnoreCaseOrEmailIgnoreCaseOrPhoneNumber(
            "+22670105001", "+22670105001", "+22670105001")).map(User::getId).contains(awa);
        assertThat(users.findFirstByUsernameIgnoreCaseOrEmailIgnoreCaseOrPhoneNumber("nobody-" + tag, null, null))
            .as("a null never names the accounts that have no e-mail address or phone number").isEmpty();
        assertThat(users.findFirstByUsernameIgnoreCaseOrPhoneNumber("nobody-" + tag, "+22670105002"))
            .map(User::getId).contains(squatter);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("sign-in: a username loads its account with the password hash it had, and its second factor is found")
    void signIn(State state) {
        fixture.enter(state);
        UUID awa = fixture.user("awa." + tag, "Awa", "Kaboré", "+22670109001", mail("awa"));
        UserMfaEnrollment enrollment = enrollments.saveAndFlush(UserMfaEnrollment.builder()
            .user(users.getReferenceById(awa)).method(MfaMethodType.TOTP).verified(true).primaryFactor(true).build());
        undo.add(() -> enrollments.deleteById(enrollment.getId()));
        CustomUserDetailsService signIn = new CustomUserDetailsService(users, assignments);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        CustomUserDetails details = (CustomUserDetails) tx.execute(status -> signIn.loadUserByUsername("AWA." + tag));

        assertThat(details.getUserId()).isEqualTo(awa);
        assertThat(details.getUsername()).isEqualTo("awa." + tag);
        assertThat(details.getPassword()).isEqualTo("hashed-password");
        assertThat(enrollments.findByUserIdAndMethod(awa, MfaMethodType.TOTP)).map(UserMfaEnrollment::isVerified)
            .contains(true);
        assertThat(enrollments.existsByUserIdAndPrimaryFactorTrue(awa)).isTrue();
        User loaded = users.findByUsernameIgnoreCase("awa." + tag).orElseThrow();
        assertThat(List.of(loaded.getFirstName(), loaded.getLastName(), loaded.getPhoneNumber(), loaded.getEmail()))
            .as("what the application reads is the same in every state")
            .containsExactly("Awa", "Kaboré", "+22670109001", mail("awa"));
        assertThat(fixture.stored(awa, "email").equals(mail("awa"))).as("readable in the table unless encrypted")
            .isEqualTo(state != State.ENCRYPTED);
        // Sign-in is by username only: an e-mail address is not a sign-in name, in any state.
        String email = mail("awa");
        assertThatThrownBy(() -> tx.execute(status -> signIn.loadUserByUsername(email)))
            .isInstanceOf(UsernameNotFoundException.class);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("uniqueness: an e-mail address or a phone number held by ANOTHER account is taken, one's own is not")
    void takenByAnotherAccount(State state) {
        fixture.enter(state);
        UUID awa = fixture.user("Awa", "Kaboré", "+22670106001", mail("awa"));
        UUID mariam = fixture.user("Mariam", "Sawadogo", "+22670106002", mail("mariam"));

        assertThat(users.existsEmailOnOtherAccount(mail("AWA"), mariam)).isTrue();
        assertThat(users.existsEmailOnOtherAccount(mail("awa"), awa)).isFalse();
        assertThat(users.existsEmailOnOtherAccount(mail("free"), awa)).isFalse();
        assertThat(users.existsByPhoneNumberInAndIdNot(Set.of("+22670106001", "22670106001", "70106001"), mariam))
            .isTrue();
        assertThat(users.existsByPhoneNumberInAndIdNot(Set.of("+22670106001", "22670106001", "70106001"), awa))
            .isFalse();
        assertThat(users.existsByPhoneNumberInAndIdNot(Set.of("+22670106999"), awa)).isFalse();
        assertThat(users.existsByPhoneNumberInAndIdNot(Set.of(), awa)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"NO_KEY", "INDEXED"})
    @DisplayName("an identifier that matches more than one account is still refused, not guessed")
    void moreThanOneAccountIsRefused(State state) {
        // Two accounts whose addresses differ only by case: the table allows it while they are not indexed.
        fixture.enter(State.NO_KEY);
        fixture.user("Awa", "Kaboré", null, mail("dup"));
        fixture.user("Mariam", "Sawadogo", null, mail("DUP"));
        fixture.enter(state);

        assertThatThrownBy(() -> users.findByEmail(mail("dup")))
            .isInstanceOf(IncorrectResultSizeDataAccessException.class);
        assertThatThrownBy(() -> accountLookup.find(mail("dup"), "226"))
            .isInstanceOf(IncorrectResultSizeDataAccessException.class);
    }

    @ParameterizedTest
    @EnumSource(value = State.class, names = {"INDEXED"})
    @DisplayName("an account written before the index key is still found, on its columns, until it is indexed")
    void anAccountNotIndexedYetIsStillFound(State state) {
        fixture.enter(State.NO_KEY);
        UUID awa = fixture.user("Awa", "Kaboré", "+22670107001", mail("awa"));
        fixture.enter(state);
        UUID mariam = fixture.user("Mariam", "Kaboré-Sawadogo", "+22670107002", mail("mariam"));

        assertThat(fixture.columns(awa).get("search_index_key_id")).isNull();
        assertThat(users.findByEmail(mail("AWA"))).map(User::getId).contains(awa);
        assertThat(users.findByPhoneNumber("+22670107001")).map(User::getId).contains(awa);
        assertThat(users.existsEmailOnOtherAccount(mail("awa"), mariam)).isTrue();
        assertThat(ids(search("abor", null))).as("the unindexed row on any fragment, the indexed one not")
            .containsExactly(awa);
        assertThat(ids(search("kabo", null))).containsExactlyInAnyOrder(awa, mariam);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the directory finds an account by the start of a word of its name, accents and case aside, in any order")
    void directoryByName(State state) {
        fixture.enter(state);
        UUID awa = fixture.user("Awa", "Kaboré", "+22670108001", mail("awa"));
        UUID mariam = fixture.user("Mariam", "Ki-Zerbo", "+22670108002", mail("mariam"));

        assertThat(ids(search("kabor", null))).containsExactly(awa);
        assertThat(ids(search("KABORÉ".toLowerCase(), null))).containsExactly(awa);
        assertThat(ids(search("zerb", null))).containsExactly(mariam);
        assertThat(ids(search("nobody" + tag, null))).isEmpty();
        if (state == State.NO_KEY) {
            // Any fragment of a name, or of the full name in either order, accents aside
            // (QA 2026-12-16 Lows: "Awa Traoré" found nobody; PersonNamePredicates).
            assertThat(ids(search("abor", null))).containsExactly(awa);
            assertThat(ids(search("kabore awa", null))).as("full name, last then first, accents aside")
                .containsExactly(awa);
            assertThat(ids(search("awa kaboré", null))).as("full name, first then last").containsExactly(awa);
            assertThat(ids(search("awa zerbo", null))).as("not one person's name").isEmpty();
        } else {
            assertThat(ids(search("Kabore", null))).as("accents aside").containsExactly(awa);
            assertThat(ids(search("kabore awa", null))).as("two words, either order").containsExactly(awa);
            assertThat(ids(search("awa kab", null))).containsExactly(awa);
            assertThat(ids(search("awa zerbo", null))).as("every word is required").isEmpty();
            assertThat(ids(search("ki", null))).as("a two-letter word, whole").containsExactly(mariam);
            assertThat(ids(search("abor", null))).as("stated loss: the middle of a word no longer matches").isEmpty();
            assertThat(ids(search("ka", null))).as("stated loss: one or two letters match only a whole word").isEmpty();
        }
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("the directory finds an account by its whole e-mail address or phone number, and by its username")
    void directoryByContact(State state) {
        fixture.enter(state);
        UUID awa = fixture.user("awa." + tag, "Awa", "Kaboré", "+22670109001", mail("awa"));
        fixture.user("Mariam", "Sawadogo", "+22670109002", mail("mariam"));

        assertThat(ids(search(mail("AWA"), null))).containsExactly(awa);
        assertThat(ids(search(null, mail("awa")))).containsExactly(awa);
        assertThat(ids(search("+22670109001", null))).containsExactly(awa);
        assertThat(ids(search("wa." + tag, null))).as("a fragment of the username, as before").containsExactly(awa);
        if (state == State.NO_KEY) {
            assertThat(ids(search(null, "awa." + tag + "@look"))).as("as today: a fragment of the address")
                .containsExactly(awa);
            assertThat(ids(search("70109001", null))).as("as today: some digits of the number").containsExactly(awa);
        } else {
            assertThat(ids(search("70 10 90 01", null))).as("the whole number, however written").containsExactly(awa);
            assertThat(ids(search(null, tag + "@look"))).as("stated loss: a fragment of the address").isEmpty();
            assertThat(ids(search("7010900", null))).as("stated loss: part of the number").isEmpty();
        }
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("staff are found by their account's e-mail address or phone number, and by name within a hospital")
    void staffByAccountIdentifier(State state) {
        fixture.enter(state);
        UUID awa = fixture.user("awa." + tag, "Awa", "Kaboré", "+22670110001", mail("awa"));
        UUID mariam = fixture.user("Mariam", "Sawadogo", "+22670110002", mail("mariam"));
        Hospital hospital = hospital();
        Staff awaStaff = staffOf(awa, hospital, "Awa Kaboré");
        staffOf(mariam, hospital, "Mariam Sawadogo");

        assertThat(staff.findByUserEmail(mail("AWA"))).extracting(Staff::getId).containsExactly(awaStaff.getId());
        assertThat(staff.findByUserPhoneNumber("+22670110001")).extracting(Staff::getId)
            .containsExactly(awaStaff.getId());
        assertThat(staff.findByUserEmail(mail("nobody"))).isEmpty();
        for (String identifier : new String[] {"awa kaboré", "awa." + tag, mail("awa")}) {
            assertThat(staff.findActiveByHospitalAndRoleAndIdentifier(hospital.getId(), null, identifier))
                .as(identifier).extracting(Staff::getId).containsExactly(awaStaff.getId());
        }
        assertThat(staff.findActiveByHospitalAndRoleAndIdentifier(hospital.getId(), null, "awa")).isEmpty();
        assertThat(staff.findActiveProvidersByHospitalAndDepartment(hospital.getId(), UUID.randomUUID())).isEmpty();
        if (state == State.ENCRYPTED) {
            assertThat(jdbc.queryForObject("SELECT name FROM hospital.staff WHERE id = ?", String.class,
                awaStaff.getId())).as("the staff copy of the name is stored encrypted").startsWith("gcm");
        }
        assertThat(staff.findById(awaStaff.getId()).orElseThrow().getName()).isEqualTo("Awa Kaboré");
    }

    @ParameterizedTest
    @EnumSource(State.class)
    void loginAliasesAndCountryBoundaries(State state) {
        fixture.enter(state);
        UUID id = fixture.user("login." + tag, "Awa", "Test", "+22600001001", mail("login"));
        staffOf(id, hospital(), "Awa Test");
        var signIn = new CustomUserDetailsService(users, assignments);
        var tx = new TransactionTemplate(transactionManager);
        for (String typed : List.of("LOGIN." + tag, mail("LOGIN").toUpperCase(), "+22600001001",
                "0022600001001", "00001001", "+226 00 00 10 01")) {
            assertThat(tx.execute(status -> signIn.loadForPasswordLogin(typed)).getUserId()).isEqualTo(id);
        }
        assertThatThrownBy(() -> tx.execute(status -> signIn.loadForPasswordLogin("+22300001001")))
            .isInstanceOf(UsernameNotFoundException.class);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    void patientAliasRequiresOwnOptInAndProofOfCurrentContact(State state) {
        fixture.enter(state);
        UUID id = fixture.user("patient." + tag, "Patient", "Test", "+22600001002", mail("patient"));
        var signIn = new CustomUserDetailsService(users, assignments);
        var tx = new TransactionTemplate(transactionManager);
        assertThat(tx.execute(status -> signIn.loadForPasswordLogin("patient." + tag)).getUserId()).isEqualTo(id);
        assertThatThrownBy(() -> tx.execute(status -> signIn.loadForPasswordLogin(mail("patient"))))
            .isInstanceOf(UsernameNotFoundException.class);
        tx.executeWithoutResult(status -> {
            User user = users.findById(id).orElseThrow();
            user.setLoginByEmail(true);
            user.setLoginByPhone(true);
            users.saveAndFlush(user);
        });
        assertThatThrownBy(() -> tx.execute(status -> signIn.loadForPasswordLogin("00001002")))
            .isInstanceOf(UsernameNotFoundException.class);
        tx.executeWithoutResult(status -> {
            User user = users.findById(id).orElseThrow();
            user.setLoginVerifiedEmail(user.getEmail());
            user.setLoginVerifiedPhone(user.getPhoneNumber());
            users.saveAndFlush(user);
        });
        assertThat(tx.execute(status -> signIn.loadForPasswordLogin(mail("PATIENT"))).getUserId()).isEqualTo(id);
        assertThat(tx.execute(status -> signIn.loadForPasswordLogin("00001002")).getUserId()).isEqualTo(id);
        tx.executeWithoutResult(status -> {
            User user = users.findById(id).orElseThrow();
            user.setEmail(mail("replacement"));
            users.saveAndFlush(user);
        });
        assertThatThrownBy(() -> tx.execute(status -> signIn.loadForPasswordLogin(mail("replacement"))))
            .isInstanceOf(UsernameNotFoundException.class);
        if (state == State.ENCRYPTED) {
            assertThat(fixture.stored(id, "login_verified_phone")).startsWith("gcm");
        }
    }

    @ParameterizedTest
    @EnumSource(State.class)
    void ambiguityRefusedBeforePassword(State state) {
        fixture.enter(state);
        UUID one = fixture.user("one." + tag, "One", "Test", "+22600001003", mail("one"));
        // Legacy, unindexed forms can coexist; both must be counted before choosing an account.
        fixture.enter(State.NO_KEY);
        fixture.user("two." + tag, "Two", "Test", "0022600001003", mail("two"));
        fixture.enter(state);
        staffOf(one, hospital(), "One Test");
        assertThat(com.example.hms.security.LoginIdentifiers.candidates(users, "00001003")).hasSize(2);
        var signIn = new CustomUserDetailsService(users, assignments);
        var tx = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() -> tx.execute(status -> signIn.loadForPasswordLogin("00001003")))
            .isInstanceOf(UsernameNotFoundException.class);
    }

    private Hospital hospital() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        Hospital hospital = hospitals.saveAndFlush(Hospital.builder().name("Clinique " + tag).code("L" + tag).build());
        undo.add(() -> jdbc.update("DELETE FROM hospital.hospitals WHERE id = ?", hospital.getId()));
        return hospital;
    }

    private Staff staffOf(UUID userId, Hospital hospital, String name) {
        User user = users.findById(userId).orElseThrow();
        Role role = new Role();
        role.setName("ROLE_LOOKUP_" + UUID.randomUUID().toString().substring(0, 8));
        role.setCode(role.getName());
        Role savedRole = roles.saveAndFlush(role);
        undo.add(() -> jdbc.update("DELETE FROM \"security\".roles WHERE id = ?", savedRole.getId()));
        UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
        assignment.setUser(user);
        assignment.setRole(savedRole);
        assignment.setHospital(hospital);
        assignment.setActive(true);
        UserRoleHospitalAssignment savedAssignment = assignments.saveAndFlush(assignment);
        undo.add(() -> jdbc.update("DELETE FROM \"security\".user_role_hospital_assignment WHERE id = ?",
            savedAssignment.getId()));
        Staff saved = staff.saveAndFlush(Staff.builder().user(user).hospital(hospital).assignment(savedAssignment)
            .name(name).active(true).build());
        undo.add(() -> jdbc.update("DELETE FROM hospital.staff WHERE id = ?", saved.getId()));
        return saved;
    }
}
