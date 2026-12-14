package com.example.hms.hl7.mllp;

import com.example.hms.enums.empi.EmpiAliasType;
import com.example.hms.model.empi.EmpiIdentityAlias;
import com.example.hms.model.empi.EmpiMasterIdentity;
import com.example.hms.repository.empi.EmpiIdentityAliasRepository;
import com.example.hms.repository.empi.EmpiMasterIdentityRepository;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.IdentifierEncryptionSwitch;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.index.IndexTestKeys;
import com.example.hms.utility.Hl7v2MessageBuilder;
import com.example.hms.utility.Hl7v2MessageBuilder.ParsedAdtMessage;
import com.example.hms.utility.Hl7v2MessageBuilder.ParsedMergeMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The record number an inbound HL7 v2 message carries in PID-3 (and MRG-1) finds the same identity
 * whether the stored number is compared in SQL (no index key), found through its blind-index entry (an
 * index key), or stored encrypted (the switch on).
 *
 * <p>The messages below are fixed samples of what sending systems emit for one fictional patient: the
 * number as registered, in another letter case, padded with blanks, with a check digit and an assigning
 * authority, and as the first of several identifiers. Each is parsed by the application's own parser
 * and looked up exactly as the inbound ADT and merge services do (the number, trimmed, as an MRN
 * alias). A number padded with zeros is a different number, and stays one, in every state.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(EncryptionKeyHolder.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("HL7 PID-3 record number: found the same with no index key, with an index key, and encrypted")
class Pid3RecordNumberLookupTest {

    enum State { NO_KEY, INDEXED, ENCRYPTED }

    private static final String MSH_A08 = "MSH|^~\\&|REGISTRATION|HGO|HMS|HOSP1|20260924120000||ADT^A08|CTRL-0001|P|2.5\r";
    private static final String REST_OF_PID = "||Fictive^Awa||19900101|F|||1 rue Fictive^^Ouagadougou^^^BF\r";

    /** As registered, with the assigning authority and the identifier type. */
    private static final String AS_REGISTERED = MSH_A08 + "PID|1||HGO-0042A^^^HGO^MR" + REST_OF_PID;
    /** A sender that lower-cases its identifiers. */
    private static final String LOWER_CASE = MSH_A08 + "PID|1||hgo-0042a^^^HGO^MR" + REST_OF_PID;
    /** A sender that pads the identifier to a fixed width with blanks. */
    private static final String BLANK_PADDED = MSH_A08 + "PID|1||  HGO-0042A      ^^^HGO^MR" + REST_OF_PID;
    /** A sender that adds a check digit and its scheme. */
    private static final String WITH_CHECK_DIGIT = MSH_A08 + "PID|1||HGO-0042A^5^M11^HGO^MR" + REST_OF_PID;
    /** The record number first, then a national identifier. */
    private static final String FIRST_OF_SEVERAL = MSH_A08 + "PID|1||HGO-0042A^^^HGO^MR~B1234567^^^CNIB^NI" + REST_OF_PID;
    /** The bare number, no component. */
    private static final String BARE = MSH_A08 + "PID|1||HGO-0042A" + REST_OF_PID;
    /** A sender that pads with zeros: another number. */
    private static final String ZERO_PADDED = MSH_A08 + "PID|1||0000HGO-0042A^^^HGO^MR" + REST_OF_PID;
    /** A number nobody holds. */
    private static final String UNKNOWN = MSH_A08 + "PID|1||HGO-9999Z^^^HGO^MR" + REST_OF_PID;

    /** A merge: the surviving number in PID-3, in lower case, and the prior one in MRG-1, padded. */
    private static final String MERGE = "MSH|^~\\&|REGISTRATION|HGO|HMS|HOSP1|20260924120000||ADT^A40|CTRL-0002|P|2.5\r"
        + "EVN|A40|20260924120000\r"
        + "PID|1||hgo-0042a^^^HGO^MR||Fictive^Awa||19900101|F\r"
        + "MRG|HGO-0077B   ^^^HGO^MR\r";

    @Autowired private EmpiIdentityAliasRepository aliases;
    @Autowired private EmpiMasterIdentityRepository masters;
    @Autowired private JdbcTemplate jdbc;

    private final Hl7v2MessageBuilder parser = new Hl7v2MessageBuilder();
    private final List<UUID> aliasIds = new ArrayList<>();
    private final List<UUID> masterIds = new ArrayList<>();
    private EncryptionKeyRing fieldBefore;
    private EncryptionKeyRing indexBefore;
    private boolean switchBefore;

    @BeforeEach
    void setUp() {
        fieldBefore = EncryptionKeyHolder.getRing();
        indexBefore = BlindIndexKeyHolder.getRing();
        switchBefore = IdentifierEncryptionSwitch.isOn();
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
    }

    @AfterEach
    void tearDown() {
        for (UUID id : aliasIds) {
            jdbc.update("DELETE FROM empi.identity_aliases WHERE id = ?", id);
        }
        for (UUID id : masterIds) {
            jdbc.update("DELETE FROM empi.master_identities WHERE id = ?", id);
        }
        HospitalContextHolder.clear();
        IdentifierEncryptionSwitch.setForTesting(switchBefore);
        EncryptionKeyHolder.setRingForTesting(fieldBefore);
        BlindIndexKeyHolder.setRingForTesting(indexBefore);
    }

    private void enter(State state) {
        EncryptionKeyHolder.setRingForTesting(IndexTestKeys.field());
        BlindIndexKeyHolder.setRingForTesting(state == State.NO_KEY ? null : IndexTestKeys.single());
        IdentifierEncryptionSwitch.setForTesting(state == State.ENCRYPTED);
    }

    /** An identity known by this record number; returns the identity's id. */
    private UUID identityWithRecordNumber(String mrn) {
        EmpiMasterIdentity identity = masters.saveAndFlush(
            EmpiMasterIdentity.builder().empiNumber("QA-" + UUID.randomUUID()).build());
        masterIds.add(identity.getId());
        EmpiIdentityAlias alias = aliases.saveAndFlush(EmpiIdentityAlias.builder().masterIdentity(identity)
            .aliasType(EmpiAliasType.MRN).aliasValue(mrn).build());
        aliasIds.add(alias.getId());
        return identity.getId();
    }

    /** The identity a record number resolves to, as the inbound services ask: trimmed, as an MRN alias. */
    private Optional<UUID> resolve(String recordNumber) {
        return aliases.findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType.MRN, recordNumber.trim())
            .map(alias -> alias.getMasterIdentity().getId());
    }

    private Optional<UUID> resolveAdt(String message) {
        ParsedAdtMessage parsed = parser.parseAdtMessage(message, "A08");
        assertThat(parsed).as("the sample parses").isNotNull();
        return resolve(parsed.mrn());
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("ADT: the number as registered, lower-cased, blank-padded, with a check digit, first of several, or bare")
    void adtMessagesResolveTheSameIdentity(State state) {
        enter(state);
        UUID awa = identityWithRecordNumber("HGO-0042A");
        identityWithRecordNumber("HGO-0077B");

        assertThat(resolveAdt(AS_REGISTERED)).contains(awa);
        assertThat(resolveAdt(LOWER_CASE)).contains(awa);
        assertThat(resolveAdt(BLANK_PADDED)).contains(awa);
        assertThat(resolveAdt(WITH_CHECK_DIGIT)).contains(awa);
        assertThat(resolveAdt(FIRST_OF_SEVERAL)).contains(awa);
        assertThat(resolveAdt(BARE)).contains(awa);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("ADT: a number padded with zeros, and an unknown one, resolve to nobody")
    void aZeroPaddedOrUnknownNumberResolvesToNobody(State state) {
        enter(state);
        identityWithRecordNumber("HGO-0042A");

        assertThat(resolveAdt(ZERO_PADDED)).isEmpty();
        assertThat(resolveAdt(UNKNOWN)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("ADT: a number registered in lower case is found by a sender that upper-cases it")
    void aNumberRegisteredInLowerCase(State state) {
        enter(state);
        UUID awa = identityWithRecordNumber("hgo-0042a");

        assertThat(resolveAdt(AS_REGISTERED)).contains(awa);
        assertThat(resolveAdt(LOWER_CASE)).contains(awa);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("A40 merge: the surviving number of PID-3 and the prior number of MRG-1 each resolve their identity")
    void mergeMessageResolvesBothIdentities(State state) {
        enter(state);
        UUID survivor = identityWithRecordNumber("HGO-0042A");
        UUID retiree = identityWithRecordNumber("HGO-0077B");

        ParsedMergeMessage parsed = parser.parseAdtA40(MERGE);

        assertThat(parsed).as("the sample parses").isNotNull();
        assertThat(resolve(parsed.survivingMrn())).contains(survivor);
        assertThat(resolve(parsed.priorMrn())).contains(retiree);
    }

    @ParameterizedTest
    @EnumSource(State.class)
    @DisplayName("what is stored: the number readable or encrypted as the switch says")
    void whatIsStored(State state) {
        enter(state);
        identityWithRecordNumber("HGO-0042A");

        String stored = jdbc.queryForObject("SELECT alias_value FROM empi.identity_aliases WHERE id = ?",
            String.class, aliasIds.get(0));
        if (state == State.ENCRYPTED) {
            assertThat(stored).startsWith("gcm").doesNotContain("HGO-0042A");
        } else {
            assertThat(stored).isEqualTo("HGO-0042A");
        }
    }
}
