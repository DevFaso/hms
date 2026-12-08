import XCTest
@testable import MediHubPatient

/// The web patient portal is the reference for the visit history and the
/// sharing screen: the app shows the same fields, in the same order, with
/// the same words. These tests read the portal's own template and
/// translations from the repository, so a field added to or removed from the
/// web page fails here until the app follows.
final class WebParityTests: XCTestCase {

    private var language: LanguageRestorer?

    override func setUp() {
        super.setUp()
        language = LanguageRestorer()
        LocalizationManager.shared.setLanguage("fr")
    }

    override func tearDown() {
        language?.restore()
        super.tearDown()
    }

    // MARK: - The portal's files

    private static var portal: URL {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent() // MediHubPatientTests
            .deletingLastPathComponent() // patient-ios-app
            .deletingLastPathComponent() // repository
            .appendingPathComponent("hospital-portal/src")
    }

    private func portalText(_ path: String) throws -> String {
        try String(contentsOf: Self.portal.appendingPathComponent(path), encoding: .utf8)
    }

    /// `PORTAL.VISITS.DATE` in the portal's French, with `{{name}}` left as written.
    private func portalFrench(_ key: String) throws -> String {
        let data = try Data(contentsOf: Self.portal.appendingPathComponent("assets/i18n/fr.json"))
        var node: Any? = try JSONSerialization.jsonObject(with: data)
        for part in key.split(separator: ".") { node = (node as? [String: Any])?[String(part)] }
        return try XCTUnwrap(node as? String, key)
    }

    private func matches(_ pattern: String, in text: String) throws -> [String] {
        let regex = try NSRegularExpression(pattern: pattern)
        return regex.matches(in: text, range: NSRange(text.startIndex..., in: text)).compactMap { match in
            Range(match.range(at: 1), in: text).map { String(text[$0]) }
        }
    }

    private func encounter(_ json: String) throws -> EncounterDTO {
        try JSONDecoder().decode(EncounterDTO.self, from: Data(json.utf8))
    }

    // MARK: - Visit history

    /// The app's label for each label of the web detail panel.
    private static let visitLabels: [String: String] = [
        "PORTAL.VISITS.VISIT_TYPE": "visit_type_label",
        "PORTAL.VISITS.DATE": "date",
        "PORTAL.VISITS.PROVIDER": "visit_provider",
        "PORTAL.VISITS.HOSPITAL_NAME_LABEL": "visit_hospital",
        "PORTAL.VISITS.DEPARTMENT": "department",
        "PORTAL.VISITS.CHIEF_COMPLAINT": "visit_reason",
        "PORTAL.VISITS.ASSESSMENT": "patient_visit_assessment",
        "PORTAL.VISITS.STATUS": "status",
    ]

    func testAVisitShowsTheWebDetailFieldsInTheWebOrder() throws {
        let template = try portalText("app/patient-portal/my-visits/my-visits.component.html")
        // Every label of the detail panel: <span class="dl">{{ 'KEY' | translate }}</span>
        let everyLabel = try matches(#"class="dl">\{\{\s*'([A-Z_.]+)'\s*\|\s*translate"#, in: template)
        XCTAssertGreaterThanOrEqual(everyLabel.count, 8, "the web template was not read: \(everyLabel)")
        // The assessment has two rows on the web (signed, or awaiting signature); only one is ever shown.
        var webLabels: [String] = []
        for key in everyLabel where webLabels.last != key { webLabels.append(key) }
        let expected = try webLabels.map { key in try XCTUnwrap(Self.visitLabels[key], "a web field the app does not show: \(key)") }

        let visit = VisitPresentation(try encounter("""
        {"id":"e1","encounterDate":"2026-11-25T08:30:00","encounterType":"CONSULTATION","staffName":"Dr Test",
         "departmentName":"Cardiologie","chiefComplaint":"Douleur thoracique","status":"COMPLETED",
         "hospitalName":"Clinique de démonstration","notes":"interne",
         "note":{"signedAt":"2026-11-25T09:00:00","assessment":"Évaluation signée","chiefComplaint":"Motif signé"}}
        """))
        XCTAssertEqual(visit.details.map { $0.labelKey }, expected)
        XCTAssertEqual(visit.details.map { $0.value }, [
            "Consultation", "25/11/2026", "Dr Test", "Clinique de démonstration", "Cardiologie",
            "Motif signé", "Évaluation signée", "Terminé",
        ])
        XCTAssertEqual(visit.title, "Consultation · Cardiologie")
        XCTAssertEqual(visit.subtitle, "Dr Test · Clinique de démonstration")
        XCTAssertEqual(visit.meta, "25/11/2026 · Motif signé")
        // The visit's free-text notes are not on the web page and not in the app.
        XCTAssertFalse(visit.details.contains { $0.value == "interne" })
    }

    func testAVisitWithNothingRecordedFallsBackLikeTheWeb() throws {
        let bare = VisitPresentation(try encounter(#"{"id":"e2","encounterType":"EMERGENCY","status":"IN_PROGRESS"}"#))
        XCTAssertEqual(bare.details.map { $0.labelKey }, ["visit_type_label", "visit_provider", "department", "status"])
        XCTAssertEqual(bare.title.components(separatedBy: " · ").last, try portalFrench("PORTAL.VISITS.GENERAL"))
        XCTAssertEqual(bare.subtitle, try portalFrench("PORTAL.VISITS.PROVIDER"))
        XCTAssertEqual(bare.details[1].value, try portalFrench("PORTAL.VISITS.NOT_ASSIGNED"))
        XCTAssertEqual(bare.meta, "")
    }

    /// A draft never reaches the patient: an unsigned note shows « not finalised ».
    func testAnUnsignedNoteShowsThatItIsNotFinalisedAndNeverItsText() throws {
        let pending = VisitPresentation(try encounter("""
        {"id":"e3","encounterType":"CONSULTATION","status":"COMPLETED","notePendingSignature":true,
         "chiefComplaint":"Fièvre","note":{"assessment":"Brouillon","chiefComplaint":"Motif brouillon"}}
        """))
        let assessment = try XCTUnwrap(pending.details.first { $0.labelKey == "patient_visit_assessment" })
        XCTAssertEqual(assessment.value, try portalFrench("PORTAL.VISITS.PENDING_SIGNATURE"))
        XCTAssertFalse(pending.details.contains { $0.value.contains("rouillon") })
        XCTAssertEqual(pending.details.first { $0.labelKey == "visit_reason" }?.value, "Fièvre")
    }

    func testTheVisitWordsAreThePortalsWords() throws {
        for (web, app) in [
            ("PORTAL.VISITS.VISIT_TYPE", "visit_type_label"), ("PORTAL.VISITS.PROVIDER", "visit_provider"),
            ("PORTAL.VISITS.NOT_ASSIGNED", "visit_not_assigned"), ("PORTAL.VISITS.GENERAL", "visit_general"),
            ("PORTAL.VISITS.HOSPITAL_NAME_LABEL", "visit_hospital"), ("PORTAL.VISITS.CHIEF_COMPLAINT", "visit_reason"),
            ("PORTAL.VISITS.ASSESSMENT", "patient_visit_assessment"),
            ("PORTAL.VISITS.PENDING_SIGNATURE", "patient_note_pending"),
        ] {
            XCTAssertEqual(app.localized, try portalFrench(web), web)
        }
    }

    // MARK: - Sharing and privacy

    private func entry(_ fields: [String: Any]) throws -> DisclosureEntryDTO {
        try JSONDecoder().decode(DisclosureEntryDTO.self, from: JSONSerialization.data(withJSONObject: fields))
    }

    // MARK: - Notifications

    private func notification(type: String?) throws -> NotificationDTO {
        var json: [String: Any] = ["id": "n1", "message": "m", "read": false]
        json["type"] = type
        return try JSONDecoder().decode(NotificationDTO.self, from: JSONSerialization.data(withJSONObject: json))
    }

    /// A notification is titled by its type, with the portal's words, in the
    /// three languages; an unknown type reads « Notification ».
    func testEveryNotificationTypeIsTitledWithThePortalsWordsInEachLanguage() throws {
        XCTAssertEqual(NotificationDTO.patientTypes.count, 11)
        for code in ["en", "fr", "es"] {
            LocalizationManager.shared.setLanguage(code)
            let data = try Data(contentsOf: Self.portal.appendingPathComponent("assets/i18n/\(code).json"))
            let root = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
            let portal = try XCTUnwrap(((root["PORTAL"] as? [String: Any])?["ENUM"] as? [String: Any])?["NOTIFICATION_TYPE"] as? [String: String])
            let generic = "screen_notification".localized
            var titles = Set<String>()
            for type in NotificationDTO.patientTypes {
                let title = try notification(type: type).typeLabel
                XCTAssertEqual(title, try XCTUnwrap(portal[type], type), "\(code) \(type)")
                XCTAssertNotEqual(title, generic, "\(code) \(type)")
                XCTAssertFalse(title.hasPrefix("notification_type_"), "\(code) \(type)")
                titles.insert(title)
            }
            XCTAssertEqual(titles.count, 11, "\(code): two types share a title")
            XCTAssertEqual(try notification(type: " lab_result ").typeLabel, portal["LAB_RESULT"])
            XCTAssertEqual(try notification(type: "SOMETHING_NEW").typeLabel, generic)
            XCTAssertEqual(try notification(type: nil).typeLabel, generic)
        }
        LocalizationManager.shared.setLanguage("fr")
        XCTAssertEqual(try notification(type: "DISCHARGE_SUMMARY").typeLabel, "Compte rendu de sortie")
        XCTAssertEqual(try notification(type: "SOMETHING_NEW").typeLabel, "Notification")
    }

    /// Every category the web page has an icon or a label for is one the app names.
    func testEveryDisclosureCategoryOfThePortalIsNamed() throws {
        let data = try Data(contentsOf: Self.portal.appendingPathComponent("assets/i18n/fr.json"))
        let root = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        let categories = try XCTUnwrap(((root["PORTAL"] as? [String: Any])?["SHARING"] as? [String: Any])?["CATEGORY"] as? [String: String])
        XCTAssertGreaterThanOrEqual(categories.count, 9)
        let unknown = try XCTUnwrap(categories["UNKNOWN"])
        for (category, french) in categories where category != "UNKNOWN" {
            let label = DisclosureFormat.categoryLabel(category)
            XCTAssertNotEqual(label, unknown, "\(category) reads as an unknown access")
            // Same words, whichever apostrophe the two files use.
            XCTAssertEqual(label.replacingOccurrences(of: "'", with: "’"), french, category)
        }
        XCTAssertEqual(DisclosureFormat.categoryLabel("SOMETHING_NEW"), unknown)
        XCTAssertEqual(DisclosureFormat.categoryLabel(nil), unknown)
    }

    func testAnAccessSaysUnderWhichRoleItWasMadeOrThatNoneWasRecorded() throws {
        let known = try entry(["category": "TREATMENT_ACCESS", "actorRole": "ROLE_DOCTOR", "hospitalName": "Clinique de démonstration"])
        let first = try XCTUnwrap(DisclosureFormat.lines(known).first)
        XCTAssertTrue(first.hasPrefix(DisclosureFormat.categoryLabel("TREATMENT_ACCESS") + " · "))
        XCTAssertTrue(first.hasSuffix(" · Clinique de démonstration"))
        XCTAssertEqual(first.components(separatedBy: " · ").count, 3)

        let unrecorded = try entry(["category": "EMERGENCY_ACCESS"])
        XCTAssertEqual(DisclosureFormat.lines(unrecorded), [
            DisclosureFormat.categoryLabel("EMERGENCY_ACCESS") + " · " + (try portalFrench("R70_PRIVACY.ROLE_NOT_RECORDED")),
        ])
    }

    /// To whom a result went and its category, never its value.
    func testAResultReleasedToTheFamilyNamesTheRecipientAndTheCategory() throws {
        let released = try entry([
            "category": "RELEASED_TO_FAMILY", "actorRole": "ROLE_DOCTOR",
            "recipientName": "Parent Test", "recipientRelationship": "PARENT", "resultCategory": "HIV",
            "description": "valeur interne",
        ])
        let lines = DisclosureFormat.lines(released)
        XCTAssertEqual(lines.count, 2)
        XCTAssertEqual(lines[1], "Communiqué à Parent Test (Parent) · Catégorie du résultat : VIH")
        XCTAssertFalse(lines.joined().contains("valeur interne"))

        let unnamed = try entry(["category": "RELEASED_TO_FAMILY", "resultCategory": "NOT_A_CATEGORY"])
        XCTAssertEqual(DisclosureFormat.lines(unnamed)[1], try portalFrench("R70_PRIVACY.RELEASED_TO_UNNAMED"))
    }

    /// A relative is named by their relationship, not by an account role, and
    /// the grant they read under stays described once withdrawn.
    func testAFamilyAccessReadNamesTheRelationshipThePartAndTheGrant() throws {
        let read = try entry([
            "category": "FAMILY_ACCESS", "actorRole": "ROLE_PATIENT", "hospitalName": "Clinique de démonstration",
            "recipientRelationship": "LEGAL_GUARDIAN", "accessedSection": "LAB_RESULTS",
            "grantStatus": "REVOKED", "grantGivenAt": "2026-03-12T10:00:00", "grantEndedAt": "2026-06-02T16:45:00",
            "grantVerifiedParentOrGuardian": true, "grantGivenAtDesk": true,
        ])
        XCTAssertEqual(DisclosureFormat.lines(read), [
            "Consulté par un proche (accès famille) · Clinique de démonstration",
            "Tuteur légal · Partie consultée : résultats d’analyses",
            "Sous l’accès donné le 12/03/2026, retiré le 02/06/2026 · Parent ou tuteur vérifié · Donné à l’accueil",
        ])

        let active = try entry([
            "category": "FAMILY_ACCESS", "accessedSection": "NOT_A_SECTION",
            "grantStatus": "ACTIVE", "grantGivenAt": "2026-03-12T10:00:00",
        ])
        XCTAssertEqual(DisclosureFormat.lines(active), [
            "Consulté par un proche (accès famille)",
            "Sous l’accès donné le 12/03/2026, toujours en cours · Donné sur le portail ou à la naissance",
        ])
        // No grant described by the server: no sentence about one.
        XCTAssertNil(DisclosureFormat.familyGrantLine(try entry(["category": "FAMILY_ACCESS", "grantStatus": "ACTIVE"])))
        XCTAssertNil(DisclosureFormat.familyGrantLine(try entry(["category": "FAMILY_ACCESS", "grantStatus": "PAUSED",
                                                             "grantGivenAt": "2026-03-12T10:00:00"])))
    }

    /// Why a minor's account does not offer the action, in the portal's words by age band.
    @MainActor
    func testAMinorReadsThePortalsNoticeForTheirAge() throws {
        func rights(_ band: String?, close: Bool, reopen: Bool) throws -> SharingPrivacyViewModel.SharingRights {
            var json: [String: Any] = ["closeSharing": close, "reopenSharing": reopen]
            json["band"] = band
            return try JSONDecoder().decode(SharingPrivacyViewModel.SharingRights.self,
                                            from: JSONSerialization.data(withJSONObject: json))
        }
        let vm = SharingPrivacyViewModel()
        XCTAssertEqual(vm.rightsNotice, "sharing_rights_unknown")
        for (band, web) in [("UNDER_13", "MINOR_RIGHTS.UNDER_13"), ("AGE_13_14", "MINOR_RIGHTS.AGE_13_14"),
                            ("AGE_15_17", "MINOR_RIGHTS.SHARING_15_17")] {
            vm.rights = try rights(band, close: band == "AGE_15_17", reopen: false)
            XCTAssertEqual(try XCTUnwrap(vm.rightsNotice).localized, try portalFrench(web), band)
        }
        vm.rights = try rights("ADULT", close: true, reopen: true)
        XCTAssertNil(vm.rightsNotice)
        // An older server that sends no band: the action it refuses is explained.
        vm.rights = try rights(nil, close: false, reopen: false)
        XCTAssertEqual(vm.rightsNotice, "sharing_requires_guardian")
        vm.rights = try rights(nil, close: true, reopen: true)
        XCTAssertNil(vm.rightsNotice)
    }

    /// Reopening the record to other hospitals asks first, as on the web.
    func testReopeningSharingAsksFirst() throws {
        let screen = try String(contentsOf: URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("MediHubPatient/Features/Sharing/SharingPrivacyView.swift"), encoding: .utf8)
        XCTAssertTrue(screen.contains("if vm.optedOut { vm.confirmingRevoke = true } else { vm.openOptOutForm() }"))
        XCTAssertEqual(screen.components(separatedBy: "vm.revokeOptOut()").count, 2,
                       "the revoke is called from the confirmation dialog only")
        XCTAssertEqual("sharing_optout_revoke_confirm".localized, try portalFrench("PORTAL.SHARING.OPT_OUT.REVOKE_CONFIRM"))
    }
}
