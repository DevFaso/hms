package com.example.hms.service.imaging;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.ImagingReportStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.ImagingReportMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.ImagingReport;
import com.example.hms.model.ImagingReportStatusHistory;
import com.example.hms.model.ImagingStudyImage;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.imaging.ImagingReportResponseDTO;
import com.example.hms.payload.dto.imaging.PatientImagingStudyDTO;
import com.example.hms.repository.ImagingOrderRepository;
import com.example.hms.repository.ImagingReportRepository;
import com.example.hms.repository.ImagingStudyImageRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.FileUploadService;
import com.example.hms.service.imaging.PatientImagingPortalService.Reader;
import com.example.hms.service.recordaccess.ProxyRecordFilter;
import com.example.hms.service.recordaccess.SensitivityClassifierImpl;
import com.example.hms.storage.StoredObject;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D2342 (r63, High): what the patient's « Imagerie » page reads. Released
 * reports only, each the patient's copy (no status trail, no signature
 * digest, no escalation), the addendum with its original, and released key
 * images; another patient's image, or an unreleased one, answers as missing.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("D2342: the patient's imaging page reads released reports only, as the patient's copy")
class PatientImagingPortalServiceTest {

    @Mock private ImagingOrderRepository orderRepository;
    @Mock private ImagingReportRepository reportRepository;
    @Mock private ImagingStudyImageRepository imageRepository;
    @Mock private FileUploadService fileUploadService;
    @Mock private RoleValidator roleValidator;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private com.example.hms.repository.EncounterRepository encounterRepository;
    @Mock private com.example.hms.repository.PriceListItemRepository priceListItemRepository;
    @Mock private com.example.hms.service.recordaccess.ProxyReadScope proxyReadScope;

    private PatientImagingPortalService service;

    private final UUID patientId = UUID.randomUUID();
    private Patient patient;
    private Hospital hospital;
    private ImagingOrder order;
    private final List<ImagingReport> reports = new ArrayList<>();
    private final List<ImagingStudyImage> images = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(proxyReadScope.current()).thenReturn(Optional.empty());
        ImagingCatalogueService catalogue = new ImagingCatalogueService(priceListItemRepository,
            mock(com.example.hms.repository.UserRepository.class), roleValidator,
            mock(com.example.hms.security.tenant.ActingScopeResolver.class), auditEventLogService,
            java.time.Clock.systemUTC());
        service = new PatientImagingPortalService(orderRepository, reportRepository, imageRepository,
            new ImagingReportMapper(), fileUploadService, roleValidator, auditEventLogService,
            encounterRepository, new ProxyRecordFilter(new SensitivityClassifierImpl(),
                mock(com.example.hms.repository.LabTestDefinitionRepository.class), proxyReadScope,
                null, null, null, null), catalogue);
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName("CHU Yalgado");
        patient = new Patient();
        patient.setId(patientId);
        // A man of 40: the fail-closed band of QA D3450 (a patient who may be pregnant) is tested on its own.
        patient.setGender("M");
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(40));
        order = order(patient);
        when(orderRepository.findByPatient_IdOrderByOrderedAtDesc(patientId)).thenAnswer(inv -> List.of(order));
        when(reportRepository.findByImagingOrder_IdIn(anyCollection())).thenAnswer(inv -> reports);
        when(reportRepository.findByImagingOrder_IdOrderByReportVersionDesc(any())).thenAnswer(inv -> reports);
        when(imageRepository.findByImagingOrder_IdInOrderByCreatedAtAsc(anyCollection())).thenAnswer(inv -> images);
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());
    }

    private ImagingOrder order(Patient owner) {
        ImagingOrder o = new ImagingOrder();
        o.setId(UUID.randomUUID());
        o.setPatient(owner);
        o.setHospital(hospital);
        o.setModality(ImagingModality.XRAY);
        o.setStudyType("Radiographie thoracique");
        o.setOrderedAt(LocalDateTime.of(2026, 11, 14, 9, 0));
        return o;
    }

    private ImagingReport report(int version, ImagingReportStatus status, boolean signed) {
        ImagingReport r = new ImagingReport();
        r.setId(UUID.randomUUID());
        r.setImagingOrder(order);
        r.setHospital(hospital);
        r.setReportVersion(version);
        r.setReportStatus(status);
        r.setFindings("findings v" + version);
        r.setImpression("impression v" + version);
        if (signed) {
            r.setSignedAt(LocalDateTime.of(2026, 11, 14, 10, version));
            r.setSignatureValue("digest-" + version);
            r.setLockReason("Signed by Dr X");
        }
        r.setCriticalResultFlaggedAt(LocalDateTime.of(2026, 11, 14, 9, 30));
        ImagingReportStatusHistory history = new ImagingReportStatusHistory();
        history.setId(UUID.randomUUID());
        history.setStatusReason("staff-only reason");
        history.setNotes("staff-only note");
        history.setImagingReport(r);
        r.getStatusHistory().add(history);
        reports.add(r);
        return r;
    }

    private ImagingStudyImage image(ImagingReport onReport) {
        ImagingStudyImage image = ImagingStudyImage.builder()
            .imagingOrder(order)
            .imagingReport(onReport)
            .hospitalId(hospital.getId())
            .storageKey("imaging-images/" + UUID.randomUUID())
            .contentType("image/png")
            .sizeBytes(10)
            .sha256("x")
            .uploadedByUserId(UUID.randomUUID())
            .build();
        image.setId(UUID.randomUUID());
        images.add(image);
        return image;
    }

    @Test
    @DisplayName("D2730: a proxy never reads a study of an HIV-tagged visit, nor its image; the patient does")
    void aSensitiveVisitsStudyStaysWithThePatient() {
        com.example.hms.model.Encounter hivVisit = new com.example.hms.model.Encounter();
        hivVisit.setId(UUID.randomUUID());
        hivVisit.setSensitivityCategory(com.example.hms.enums.SensitivityCategory.HIV);
        order.setEncounterId(hivVisit.getId());
        when(encounterRepository.findWithDepartmentByIdIn(anyCollection())).thenReturn(List.of(hivVisit));
        report(1, ImagingReportStatus.FINAL, true);
        ImagingStudyImage onStudy = image(null);
        when(imageRepository.findById(onStudy.getId())).thenReturn(Optional.of(onStudy));

        assertThat(service.studiesOf(patientId, Reader.PATIENT)).hasSize(1);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).isEmpty();
        UUID imageId = onStudy.getId();
        assertThatThrownBy(() -> service.openImage(patientId, imageId, Reader.PROXY))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("D2730: an untagged visit's study reaches the proxy; an unreadable visit fails closed")
    void anUntaggedVisitsStudyReachesTheProxy() {
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        order.setEncounterId(visit.getId());
        when(encounterRepository.findWithDepartmentByIdIn(anyCollection())).thenReturn(List.of(visit));
        report(1, ImagingReportStatus.FINAL, true);

        assertThat(service.studiesOf(patientId, Reader.PROXY)).hasSize(1);

        when(encounterRepository.findWithDepartmentByIdIn(anyCollection())).thenReturn(List.of());
        assertThat(service.studiesOf(patientId, Reader.PROXY)).isEmpty();
    }

    @Test
    @DisplayName("D3154 (provisoire): an obstetric study of an untagged visit stays with the patient; a chest X-ray of that visit reaches the proxy")
    void anObstetricStudyOfAnUntaggedVisitStaysWithThePatient() {
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        when(encounterRepository.findWithDepartmentByIdIn(anyCollection())).thenReturn(List.of(visit));
        ImagingOrder chest = order;
        chest.setEncounterId(visit.getId());
        report(1, ImagingReportStatus.FINAL, true);
        ImagingOrder obstetric = order(patient);
        obstetric.setEncounterId(visit.getId());
        obstetric.setModality(ImagingModality.ULTRASOUND);
        obstetric.setStudyType("Échographie obstétricale T1");
        order = obstetric;
        report(1, ImagingReportStatus.FINAL, true);
        ImagingStudyImage obstetricImage = image(null);
        when(imageRepository.findById(obstetricImage.getId())).thenReturn(Optional.of(obstetricImage));
        when(orderRepository.findByPatient_IdOrderByOrderedAtDesc(patientId)).thenReturn(List.of(chest, obstetric));

        assertThat(service.studiesOf(patientId, Reader.PATIENT)).extracting(PatientImagingStudyDTO::imagingOrderId)
            .containsExactlyInAnyOrder(chest.getId(), obstetric.getId());
        assertThat(service.studiesOf(patientId, Reader.PROXY)).extracting(PatientImagingStudyDTO::imagingOrderId)
            .containsExactly(chest.getId());
        UUID imageId = obstetricImage.getId();
        assertThatThrownBy(() -> service.openImage(patientId, imageId, Reader.PROXY))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("D3154: a released study whose order names no visit reaches the proxy, with its image")
    void aStudyWithNoVisitReachesTheProxy() {
        order.setEncounterId(null);
        report(1, ImagingReportStatus.FINAL, true);
        ImagingStudyImage onStudy = image(null);
        when(imageRepository.findById(onStudy.getId())).thenReturn(Optional.of(onStudy));
        StoredObject stored = mock(StoredObject.class);
        when(fileUploadService.openStoredFile(eq(onStudy.getStorageKey()), anyString())).thenReturn(stored);

        assertThat(service.studiesOf(patientId, Reader.PROXY)).hasSize(1);
        assertThat(service.openImage(patientId, onStudy.getId(), Reader.PROXY).imageId()).isEqualTo(onStudy.getId());
    }

    @Test
    @DisplayName("D3154: a visit-less study's unsigned report still stays with the care team for a proxy")
    void aStudyWithNoVisitIsShownOnlyOnceReleased() {
        order.setEncounterId(null);
        report(1, ImagingReportStatus.DRAFT, false);

        assertThat(service.studiesOf(patientId, Reader.PROXY)).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', nullValues = "-", value = {
        "ULTRASOUND | Échographie obstétricale T2 | Abdomen | -",
        "ULTRASOUND | Échographie pelvienne | - | -",
        "ULTRASOUND | Échographie endovaginale | - | -",
        "ULTRASOUND | Transvaginal ultrasound | - | -",
        "FLUOROSCOPY | Hystérosalpingographie | - | -",
        "ULTRASOUND | Échographie abdominale | Abdomen | Grossesse ? aménorrhée 8 SA",
        "MRI | IRM | Pelvis | -",
        "ULTRASOUND | Ecografía | Útero y ovarios | -",
    })
    @DisplayName("D3154 (provisoire): a visit-less obstetric, pelvic or gynaecological study stays with the patient")
    void aVisitlessStudyThatMayRevealAPregnancyStaysWithThePatient(ImagingModality modality, String studyType,
                                                                   String bodyRegion, String question) {
        order.setEncounterId(null);
        order.setModality(modality);
        order.setStudyType(studyType);
        order.setBodyRegion(bodyRegion);
        order.setClinicalQuestion(question);
        report(1, ImagingReportStatus.FINAL, true);
        ImagingStudyImage onStudy = image(null);
        when(imageRepository.findById(onStudy.getId())).thenReturn(Optional.of(onStudy));

        assertThat(service.studiesOf(patientId, Reader.PATIENT)).hasSize(1);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).isEmpty();
        UUID imageId = onStudy.getId();
        assertThatThrownBy(() -> service.openImage(patientId, imageId, Reader.PROXY))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', nullValues = "-", value = {
        "MAMMOGRAPHY | Mammographie bilatérale | Seins | Dépistage",
        "XRAY | Radiographie thorax face et profil | Thorax | Toux",
        "ULTRASOUND | Échographie abdominale (homme de 40 ans) | Abdomen | Douleur hypochondre droit",
        "CT | Scanner cérébral | Crâne | -",
        "CT | Computerised tomography | Head | -",
    })
    @DisplayName("D3154: any other visit-less study reaches the proxy, mammography included")
    void anyOtherVisitlessStudyReachesTheProxy(ImagingModality modality, String studyType,
                                               String bodyRegion, String question) {
        order.setEncounterId(null);
        order.setModality(modality);
        order.setStudyType(studyType);
        order.setBodyRegion(bodyRegion);
        order.setClinicalQuestion(question);
        report(1, ImagingReportStatus.FINAL, true);

        assertThat(service.studiesOf(patientId, Reader.PROXY)).hasSize(1);
    }

    // ── QA D3450 (r70, High): the catalogue flag, and the fail-closed band ───────────────

    private void aGirlOf(int years) {
        patient.setGender("F");
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(years));
    }

    private com.example.hms.model.PriceListItem catalogueExam(Boolean mayRevealPregnancy) {
        com.example.hms.model.PriceListItem item = com.example.hms.model.PriceListItem.builder()
            .hospitalId(hospital.getId()).code("IMG-01").label(order.getStudyType())
            .category(com.example.hms.enums.PriceListCategory.IMAGING)
            .mayRevealPregnancy(mayRevealPregnancy).build();
        item.setId(UUID.randomUUID());
        order.setCatalogueItemId(item.getId());
        when(priceListItemRepository.findUnscopedByHospitalIdAndIdIn(eq(hospital.getId()), anyCollection()))
            .thenReturn(List.of(item));
        return item;
    }

    @Test
    @DisplayName("D3450, the r70 case: « Échographie du 1er trimestre », region Abdomen, in an untagged visit of a 15-year-old never reaches her mother")
    void theFirstTrimesterUltrasoundOfR70StaysWithThePatient() {
        aGirlOf(15);
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        when(encounterRepository.findWithDepartmentByIdIn(anyCollection())).thenReturn(List.of(visit));
        order.setEncounterId(visit.getId());
        order.setModality(ImagingModality.ULTRASOUND);
        order.setStudyType("Échographie du 1er trimestre");
        order.setBodyRegion("Abdomen");
        report(1, ImagingReportStatus.FINAL, true);
        ImagingStudyImage onStudy = image(null);
        when(imageRepository.findById(onStudy.getId())).thenReturn(Optional.of(onStudy));

        assertThat(service.studiesOf(patientId, Reader.PATIENT)).hasSize(1);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).isEmpty();
        UUID imageId = onStudy.getId();
        assertThatThrownBy(() -> service.openImage(patientId, imageId, Reader.PROXY))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', nullValues = "-", value = {
        "ULTRASOUND | Échographie abdominale | Abdomen",
        "ULTRASOUND | Échographie thyroïdienne | Cou",
        "ULTRASOUND | Bilan | -",
        "OTHER | Écho | -",
        "XRAY | ASP | -",
        "XRAY | Radiographie du rachis lombaire | -",
        "CT | Scanner abdominal | -",
        "CT | TDM TAP | -",
        "MRI | IRM | Abdomen",
    })
    @DisplayName("D3450 (provisoire), fail closed: for a girl of 15 any ultrasound and any abdominal or pelvic study is held back, though no word names a pregnancy")
    void anUnclearedStudyOfAPatientWhoMayBePregnantStaysWithThePatient(ImagingModality modality, String studyType,
                                                                      String bodyRegion) {
        aGirlOf(15);
        order.setEncounterId(null);
        order.setModality(modality);
        order.setStudyType(studyType);
        order.setBodyRegion(bodyRegion);
        report(1, ImagingReportStatus.FINAL, true);

        assertThat(service.studiesOf(patientId, Reader.PATIENT)).hasSize(1);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).isEmpty();
    }

    @Test
    @DisplayName("D3450: the band is 10 to 55, sex not recorded as male; unknown sex or age is inside it")
    void theFailClosedBandIsTenToFiftyFive() {
        order.setEncounterId(null);
        order.setModality(ImagingModality.ULTRASOUND);
        order.setStudyType("Échographie abdominale");
        report(1, ImagingReportStatus.FINAL, true);

        aGirlOf(9);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("9 years").hasSize(1);
        aGirlOf(10);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("10 years").isEmpty();
        aGirlOf(55);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("55 years").isEmpty();
        aGirlOf(56);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("56 years").hasSize(1);
        patient.setGender("M");
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(30));
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("a man of 30").hasSize(1);
        patient.setGender(null);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("sex not recorded").isEmpty();
        patient.setGender("F");
        patient.setDateOfBirth(null);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("age not recorded").isEmpty();
    }

    @Test
    @DisplayName("D3450: a catalogue exam the hospital cleared reaches the proxy; flagged, it never does, whatever its name")
    void theCatalogueFlagDecides() {
        aGirlOf(15);
        order.setEncounterId(null);
        order.setModality(ImagingModality.ULTRASOUND);
        order.setStudyType("Échographie abdominale");
        report(1, ImagingReportStatus.FINAL, true);

        com.example.hms.model.PriceListItem exam = catalogueExam(null);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("nobody decided: held back").isEmpty();

        exam.setMayRevealPregnancy(false);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("cleared").hasSize(1);

        order.setClinicalQuestion("Douleurs, grossesse de 8 SA ?");
        assertThat(service.studiesOf(patientId, Reader.PROXY))
            .as("cleared exam, but this order's question names a pregnancy").isEmpty();

        order.setClinicalQuestion(null);
        order.setModality(ImagingModality.XRAY);
        order.setStudyType("Radiographie du thorax");
        exam.setMayRevealPregnancy(true);
        patient.setGender("M");
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("flagged, even for a man's chest X-ray").isEmpty();
        assertThat(service.studiesOf(patientId, Reader.PATIENT)).hasSize(1);
    }

    @Test
    @DisplayName("D3450: the flag is read at the order's own hospital; an item that cannot be read decides nothing")
    void anUnreadableCatalogueItemDecidesNothing() {
        aGirlOf(15);
        order.setEncounterId(null);
        order.setModality(ImagingModality.ULTRASOUND);
        order.setStudyType("Échographie abdominale");
        order.setCatalogueItemId(UUID.randomUUID());
        report(1, ImagingReportStatus.FINAL, true);
        when(priceListItemRepository.findUnscopedByHospitalIdAndIdIn(eq(hospital.getId()), anyCollection()))
            .thenReturn(List.of());

        assertThat(service.studiesOf(patientId, Reader.PROXY)).isEmpty();
        verify(priceListItemRepository).findUnscopedByHospitalIdAndIdIn(eq(hospital.getId()), anyCollection());
    }

    @Test
    @DisplayName("D3450: the verified parent of a child under the adolescent age still reads an uncleared study, never a named or flagged one")
    void theVerifiedParentOfAChildReadsAnUnclearedStudy() {
        aGirlOf(10);
        order.setEncounterId(null);
        order.setModality(ImagingModality.ULTRASOUND);
        order.setStudyType("Échographie abdominale");
        report(1, ImagingReportStatus.FINAL, true);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("a caregiver with no verified link").isEmpty();

        when(proxyReadScope.current()).thenReturn(Optional.of(new com.example.hms.service.recordaccess.ProxyReadContext(
            UUID.randomUUID(), patientId, com.example.hms.enums.ProxyRelationship.PARENT, true, java.util.Set.of())));
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("the verified parent of a 10-year-old").hasSize(1);

        order.setStudyType("Échographie obstétricale");
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("a named study: no proxy at all").isEmpty();

        order.setStudyType("Échographie abdominale");
        aGirlOf(15);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("the verified parent of a 15-year-old").isEmpty();
    }

    // ── Review of #1290: what the proxy would read with the study; a clearance under another name ──

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"findings", "impression", "recommendations", "title"})
    @DisplayName("review of #1290: a released report that names a pregnancy keeps the study, and its images, from the proxy; the patient reads it")
    void aReportThatNamesAPregnancyStaysWithThePatient(String field) {
        // A man's chest X-ray by its order: only the report says what it is.
        order.setEncounterId(null);
        ImagingReport read = report(1, ImagingReportStatus.FINAL, true);
        String text = "Découverte fortuite : grossesse évolutive de 9 SA.";
        switch (field) {
            case "findings" -> read.setFindings(text);
            case "impression" -> read.setImpression(text);
            case "recommendations" -> read.setRecommendations(text);
            default -> read.setReportTitle("Échographie obstétricale");
        }
        ImagingStudyImage onStudy = image(null);
        when(imageRepository.findById(onStudy.getId())).thenReturn(Optional.of(onStudy));

        assertThat(service.studiesOf(patientId, Reader.PATIENT)).hasSize(1);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).isEmpty();
        UUID imageId = onStudy.getId();
        assertThatThrownBy(() -> service.openImage(patientId, imageId, Reader.PROXY))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("review of #1290: an image caption that names a pregnancy keeps the study from the proxy; an unreleased report's text does not count")
    void aCaptionThatNamesAPregnancyStaysWithThePatient() {
        order.setEncounterId(null);
        report(1, ImagingReportStatus.FINAL, true);
        ImagingReport draft = report(2, ImagingReportStatus.DRAFT, false);
        draft.setFindings("grossesse ?");
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("the draft is nobody's to read yet").hasSize(1);

        ImagingStudyImage captioned = image(null);
        captioned.setCaption("Sac gestationnel intra-utérin");
        when(imageRepository.findById(captioned.getId())).thenReturn(Optional.of(captioned));

        assertThat(service.studiesOf(patientId, Reader.PROXY)).isEmpty();
        assertThat(service.studiesOf(patientId, Reader.PATIENT)).hasSize(1);
        UUID imageId = captioned.getId();
        assertThatThrownBy(() -> service.openImage(patientId, imageId, Reader.PROXY))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("review of #1290: a region the report's author typed is read; the order's own region carried by the report is not read twice")
    void aRegionTheReportsAuthorTypedIsRead() {
        order.setEncounterId(null);
        ImagingReport read = report(1, ImagingReportStatus.FINAL, true);
        // A cleared pelvis X-ray: the exam's own region is the order's, and the report inherits it.
        order.setStudyType("Radiographie du bassin");
        order.setBodyRegion("Bassin");
        catalogueExam(false).setImagingBodyRegion("Bassin");
        read.setBodyRegion("bassin ");
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("the exam's own region, cleared").hasSize(1);

        read.setBodyRegion("Utérus");
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("typed by the report's author").isEmpty();
        assertThat(service.studiesOf(patientId, Reader.PATIENT)).hasSize(1);
    }

    @Test
    @DisplayName("review of #1290: on a cleared exam, a pelvic region the orderer typed still keeps the study from the proxy")
    void aTypedRegionOnAClearedExamStaysWithThePatient() {
        order.setEncounterId(null);
        report(1, ImagingReportStatus.FINAL, true);
        catalogueExam(false);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("cleared, nothing typed").hasSize(1);

        order.setBodyRegion("Utérus");
        assertThat(service.studiesOf(patientId, Reader.PROXY)).isEmpty();
    }

    @Test
    @DisplayName("review of #1290: an order placed before its catalogue line was renamed is not cleared by the line's new decision")
    void aClearanceUnderAnotherNameDoesNotCount() {
        aGirlOf(15);
        order.setEncounterId(null);
        order.setModality(ImagingModality.ULTRASOUND);
        order.setStudyType("Échographie abdominale");
        report(1, ImagingReportStatus.FINAL, true);
        com.example.hms.model.PriceListItem line = catalogueExam(false);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("cleared under this name").hasSize(1);

        // The line is renamed and cleared again as something else: the order keeps its own name.
        line.setLabel("Radiographie du thorax");
        line.setMayRevealPregnancy(false);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("read as undecided: held back").isEmpty();
    }

    @Test
    @DisplayName("review of #1290: a study that does not say where it is, and a birth date nobody can believe, are held back")
    void anUnknownBodyPartAndAnImplausibleAgeAreHeldBack() {
        order.setEncounterId(null);
        order.setModality(ImagingModality.MRI);
        order.setStudyType("IRM");
        report(1, ImagingReportStatus.FINAL, true);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("a man of 40").hasSize(1);

        aGirlOf(30);
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("a woman of 30, « IRM » and no region").isEmpty();
        order.setBodyRegion("Genou");
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("the knee").hasSize(1);

        order.setBodyRegion("Abdomen");
        patient.setDateOfBirth(java.time.LocalDate.of(1900, 1, 1));
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("born 1900-01-01: age unknown").isEmpty();
        patient.setDateOfBirth(java.time.LocalDate.now().plusDays(1));
        assertThat(service.studiesOf(patientId, Reader.PROXY)).as("born tomorrow: age unknown").isEmpty();
    }

    @Test
    @DisplayName("a draft or preliminary read never reaches the patient; nor does a study with only those")
    void unsignedReadsStayWithTheCareTeam() {
        report(1, ImagingReportStatus.PRELIMINARY, false);
        report(2, ImagingReportStatus.DRAFT, false);

        assertThat(service.studiesOf(patientId, Reader.PATIENT)).isEmpty();
    }

    @Test
    @DisplayName("the signed original, then its signed addendum; an unsigned addendum and a voided read stay out")
    void releasedVersionsOldestFirst() {
        ImagingReport original = report(1, ImagingReportStatus.FINAL, true);
        ImagingReport addendum = report(2, ImagingReportStatus.ADDENDUM, true);
        report(3, ImagingReportStatus.ADDENDUM, false);
        report(4, ImagingReportStatus.CANCELLED, true);

        List<PatientImagingStudyDTO> studies = service.studiesOf(patientId, Reader.PATIENT);

        assertThat(studies).hasSize(1);
        assertThat(studies.get(0).hospitalName()).isEqualTo("CHU Yalgado");
        assertThat(studies.get(0).reports()).extracting(ImagingReportResponseDTO::getId)
            .containsExactly(original.getId(), addendum.getId());
        assertThat(studies.get(0).reports().get(1).getSignedAt()).isEqualTo(addendum.getSignedAt());
    }

    @Test
    @DisplayName("each report is the patient's copy: no status trail, digest, lock reason or escalation (D1960)")
    void thePatientsCopyOnly() {
        report(1, ImagingReportStatus.FINAL, true);

        ImagingReportResponseDTO copy = service.studiesOf(patientId, Reader.PATIENT).get(0).reports().get(0);

        assertThat(copy.getImpression()).isEqualTo("impression v1");
        assertThat(copy.getStatusHistory()).isNullOrEmpty();
        assertThat(copy.getSignatureValue()).isNull();
        assertThat(copy.getLockReason()).isNull();
        assertThat(copy.getCriticalResultFlaggedAt()).isNull();
    }

    @Test
    @DisplayName("images: on the study and on a released report, never on an unsigned addendum")
    void releasedImagesOnly() {
        ImagingReport original = report(1, ImagingReportStatus.FINAL, true);
        ImagingReport pendingAddendum = report(2, ImagingReportStatus.ADDENDUM, false);
        ImagingStudyImage onStudy = image(null);
        ImagingStudyImage onReport = image(original);
        onStudy.setCaption("B");
        onReport.setCaption("a");
        image(pendingAddendum);

        PatientImagingStudyDTO study = service.studiesOf(patientId, Reader.PATIENT).get(0);

        assertThat(study.images()).extracting(i -> i.id()).containsExactly(onReport.getId(), onStudy.getId());
        assertThat(study.images()).allSatisfy(i -> assertThat(i.uploadedByUserId()).isNull());
    }

    @Test
    @DisplayName("every read is audited by ids, and says when a proxy read it")
    void readsAreAudited() {
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        order.setEncounterId(visit.getId());
        when(encounterRepository.findWithDepartmentByIdIn(anyCollection())).thenReturn(List.of(visit));
        report(1, ImagingReportStatus.FINAL, true);

        service.studiesOf(patientId, Reader.PROXY);

        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(AuditEventType.DATA_ACCESS);
        assertThat(audit.getValue().getPatientId()).isEqualTo(patientId);
        assertThat(audit.getValue().getEventDescription())
            .isEqualTo("Imaging reports of patient " + patientId + " read on the patient portal by a proxy (1 studies)")
            .doesNotContain("impression");
    }

    @Test
    @DisplayName("an image of another patient's study answers as a missing id, and nothing is opened")
    void anotherPatientsImageIsMissing() {
        report(1, ImagingReportStatus.FINAL, true);
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        order.setPatient(other);
        ImagingStudyImage image = image(null);
        when(imageRepository.findById(image.getId())).thenReturn(Optional.of(image));

        assertThatThrownBy(() -> service.openImage(patientId, image.getId(), Reader.PATIENT))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(fileUploadService, never()).openStoredFile(anyString(), anyString());
    }

    @Test
    @DisplayName("an image of the patient's own study before its report is signed answers as a missing id")
    void anUnreleasedImageIsMissing() {
        report(1, ImagingReportStatus.PRELIMINARY, false);
        ImagingStudyImage image = image(null);
        when(imageRepository.findById(image.getId())).thenReturn(Optional.of(image));

        assertThatThrownBy(() -> service.openImage(patientId, image.getId(), Reader.PATIENT))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(fileUploadService, never()).openStoredFile(anyString(), anyString());
    }

    @Test
    @DisplayName("a released image of the patient's own study opens, and the read is audited")
    void aReleasedImageOpens() {
        report(1, ImagingReportStatus.FINAL, true);
        ImagingStudyImage image = image(null);
        when(imageRepository.findById(image.getId())).thenReturn(Optional.of(image));
        StoredObject stored = mock(StoredObject.class);
        when(fileUploadService.openStoredFile(eq(image.getStorageKey()), anyString())).thenReturn(stored);

        var content = service.openImage(patientId, image.getId(), Reader.PATIENT);

        assertThat(content.object()).isSameAs(stored);
        assertThat(content.contentType()).isEqualTo("image/png");
        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventDescription()).isEqualTo("Imaging image " + image.getId()
            + " of imaging order " + order.getId() + " viewed on the patient portal");
    }

    @Test
    @DisplayName("QA D2464: a withdrawn image reaches neither the patient's page nor their image read")
    void aWithdrawnImageIsGone() {
        report(1, ImagingReportStatus.FINAL, true);
        ImagingStudyImage kept = image(null);
        ImagingStudyImage withdrawn = image(null);
        withdrawn.setWithdrawnAt(LocalDateTime.now());
        when(imageRepository.findById(withdrawn.getId())).thenReturn(Optional.of(withdrawn));

        assertThat(service.studiesOf(patientId, Reader.PATIENT).get(0).images()).extracting(i -> i.id())
            .containsExactly(kept.getId());
        assertThatThrownBy(() -> service.openImage(patientId, withdrawn.getId(), Reader.PATIENT))
            .isInstanceOf(ResourceNotFoundException.class);
    }
}
