import Foundation

// MARK: - Encounter / Visit Models

struct EncounterPatientNote: Codable, Hashable {
    let signedAt: String?
    let assessment: String?
    let chiefComplaint: String?
    var isSigned: Bool { !(signedAt ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
}

struct EncounterDTO: Codable, Identifiable, Hashable {
    let note: EncounterPatientNote?
    let notePendingSignature: Bool?
    let id: String?

    // Backend field names (EncounterResponseDTO.java)
    let encounterDate: String?
    let encounterType: String?
    let staffName: String?
    let departmentName: String?
    let chiefComplaint: String?
    let diagnosisSummary: String?
    let status: String?
    let notes: String?
    let hospitalName: String?
    let appointmentReason: String?

    // Computed aliases used by views
    var date: String? { encounterDate }
    /// The encounter type in the app's language, not the wire value.
    var type: String? { EnumLabel.label(.encounterType, encounterType) }
    var providerName: String? { staffName }
    var department: String? { departmentName }
    var signedAssessment: String? { note?.isSigned == true ? note?.assessment : nil }
    var reason: String? {
        [note?.isSigned == true ? note?.chiefComplaint : nil, chiefComplaint, appointmentReason]
            .compactMap { $0 }.first { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    }
    var diagnosis: String? { diagnosisSummary }
    var doctorName: String? { staffName }
}

// MARK: - After Visit Summary

struct AfterVisitSummaryDTO: Codable, Identifiable {
    let pendingSignature: Bool?
    let id: String?

    // Patient
    let patientName: String?
    let patientMrn: String?

    // Encounter
    let encounterId: String?
    let encounterType: String?

    // Hospital
    let hospitalName: String?

    // Provider
    let dischargingProviderName: String?

    // Dates
    let dischargeDate: String?
    let dischargeTime: String?

    // Disposition / diagnoses
    let disposition: String?
    let dischargeDiagnosis: String?
    let hospitalCourse: String?
    let dischargeCondition: String?

    // Instructions
    let activityRestrictions: String?
    let dietInstructions: String?
    let woundCareInstructions: String?
    let followUpInstructions: String?
    let warningSigns: String?
    let patientEducationProvided: String?

    // Medication reconciliation (keep generic for now)
    let medicationReconciliation: [MedicationReconciliationDTO]?
    let pendingTestResults: [PendingTestResultDTO]?
    let followUpAppointments: [FollowUpAppointmentDTO]?
    let equipmentAndSupplies: [String]?

    // Finalization
    let isFinalized: Bool?
    let finalizedAt: String?
    let additionalNotes: String?

    // Convenience aliases for views
    var providerName: String? { dischargingProviderName }
    var encounterDate: String? { dischargeDate ?? dischargeTime }
    var department: String? { nil }
    var chiefComplaint: String? { hospitalCourse }
    var diagnoses: [String]? {
        guard let d = dischargeDiagnosis, !d.isEmpty else { return nil }
        return [d]
    }
    var treatmentSummary: String? { hospitalCourse }
    var instructions: String? { followUpInstructions }
    var followUpDate: String? {
        followUpAppointments?.first?.appointmentDate
    }
    var medications: [String]? {
        medicationReconciliation?.compactMap {
            [$0.medicationName, $0.dosage, $0.frequency].compactMap { $0 }.joined(separator: " ")
        }
    }
    var status: String? {
        isFinalized == true ? "Finalized" : "Draft"
    }
}

// MARK: - Discharge sub-DTOs

/// The backend's `MedicationReconciliationDTO.reconciliationAction` (an enum
/// serialised as a String — `CONTINUED`, `STOPPED`, `NEW`, `MODIFIED`, `HELD`)
/// was previously read here as `action`, which silently produced `nil` and made
/// the medication action blank on the iOS Visit Summaries screen even when the
/// backend had populated the value. Decode the canonical key and accept the
/// legacy key as a fallback so older response shapes still parse cleanly.
/// Tracked in docs/avs-mobile-user-stories.md (US-AVS-006).
struct MedicationReconciliationDTO: Codable {
    let medicationName: String?
    let dosage: String?
    let frequency: String?
    let route: String?
    let reconciliationAction: String?

    /// Legacy alias kept so existing call sites (`med.action`) keep compiling.
    var action: String? {
        reconciliationAction
    }

    private enum CodingKeys: String, CodingKey {
        case medicationName, dosage, frequency, route
        case reconciliationAction
        case action // legacy fallback
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        medicationName = try c.decodeIfPresent(String.self, forKey: .medicationName)
        dosage = try c.decodeIfPresent(String.self, forKey: .dosage)
        frequency = try c.decodeIfPresent(String.self, forKey: .frequency)
        route = try c.decodeIfPresent(String.self, forKey: .route)
        // Prefer the canonical key, fall back to the legacy one.
        reconciliationAction = try c.decodeIfPresent(String.self, forKey: .reconciliationAction)
            ?? c.decodeIfPresent(String.self, forKey: .action)
    }

    init(medicationName: String?, dosage: String?, frequency: String?, route: String?, reconciliationAction: String?) {
        self.medicationName = medicationName
        self.dosage = dosage
        self.frequency = frequency
        self.route = route
        self.reconciliationAction = reconciliationAction
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encodeIfPresent(medicationName, forKey: .medicationName)
        try c.encodeIfPresent(dosage, forKey: .dosage)
        try c.encodeIfPresent(frequency, forKey: .frequency)
        try c.encodeIfPresent(route, forKey: .route)
        try c.encodeIfPresent(reconciliationAction, forKey: .reconciliationAction)
    }
}

struct PendingTestResultDTO: Codable {
    let testName: String?
    let expectedDate: String?
    let notes: String?
}

struct FollowUpAppointmentDTO: Codable {
    let providerName: String?
    let specialty: String?
    let appointmentDate: String?
    let notes: String?
}

// MARK: - Care Team (matches backend CareTeamDTO.java)

struct CareTeamDTO: Codable {
    let primaryCare: PrimaryCareEntry?
    let primaryCareHistory: [PrimaryCareEntry]?

    /// Flatten into displayable members list
    var allMembers: [PrimaryCareEntry] {
        var list: [PrimaryCareEntry] = []
        if let pc = primaryCare { list.append(pc) }
        if let history = primaryCareHistory {
            list.append(contentsOf: history.filter { !$0.current })
        }
        return list
    }
}

struct PrimaryCareEntry: Codable, Identifiable {
    let id: String?
    let hospitalId: String?
    let hospitalName: String?
    let doctorUserId: String?
    let doctorDisplay: String?
    let startDate: String?
    let endDate: String?
    let current: Bool

    // Convenience for views
    var displayName: String { doctorDisplay ?? "provider".localized }
}

// Legacy — kept so CareTeamMemberRow still compiles if referenced
struct CareTeamMemberDTO: Codable, Identifiable {
    var id: String? { name }
    let name: String?
    let role: String?
    let specialty: String?
    let phone: String?
    let email: String?
    let isPrimary: Bool?
}

// MARK: - Document Models

struct DocumentDTO: Codable, Identifiable {
    let id: String?
    // What PatientDocumentResponseDTO actually serialises.
    let displayName: String?
    let mimeType: String?
    let documentType: String?
    let fileSizeBytes: Int?
    let collectionDate: String?
    let createdAt: String?
    let notes: String?
    let uploadedByDisplayName: String?
    // Scaffold-era names, kept optional so an older payload still decodes.
    let fileName: String?
    let fileType: String?
    let fileSize: Int?
    let uploadedAt: String?
    let description: String?
    let category: String?
    let uploadedBy: String?
    let downloadUrl: String?

    var title: String { displayName ?? fileName ?? "document".localized }
    var kind: String? { documentType ?? category }
    var date: String? { (createdAt ?? uploadedAt).map(PatientDate.day) }
}

// MARK: - Notification Models

struct NotificationDTO: Codable, Identifiable {
    let id: String?
    let title: String?
    let message: String?
    let type: String?
    let read: Bool?
    let createdAt: String?
    let actionUrl: String?

    var isRead: Bool {
        read ?? false
    }

    /// The types a patient receives, as the web portal names them
    /// (`PORTAL.ENUM.NOTIFICATION_TYPE`).
    static let patientTypes = [
        "ADMIN_MESSAGE", "ANNOUNCEMENT", "APPOINTMENT_REMINDER", "BREAK_GLASS_OPT_OUT_OVERRIDE",
        "CHAT_MESSAGE", "CONSULTATION_UPDATE", "DISCHARGE_SUMMARY", "LAB_RESULT",
        "MEDICATION_REFILL", "PHARMACY_EVENT", "PRENATAL_REMINDER",
    ]

    /// The row's title: the label of the notification's type. The server
    /// sends no title, so a fixed fallback made every row read the same. A
    /// type this build does not know reads « Notification ».
    var typeLabel: String {
        let wire = (type ?? "").trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard Self.patientTypes.contains(wire) else { return "screen_notification".localized }
        return ("notification_type_" + wire.lowercased()).localized
    }
}

// MARK: - Chat / Message Models

/// Mirrors the backend `ChatConversationSummaryDTO` field for field, and the
/// Android `ChatConversationDto`. A conversation is identified by the OTHER
/// participant's user id — there is no separate thread entity.
struct ChatConversationDTO: Codable, Identifiable, Hashable {
    let conversationUserId: String
    let conversationUserName: String?
    let lastMessageContent: String?
    let lastMessageTimestamp: String?
    let hospitalId: String?
    let lastMessageRead: Bool?
    let unreadCount: Int?

    var id: String { conversationUserId }
}

/// Mirrors the backend `ChatMessageResponseDTO`. Note `timestamp`, not
/// `sentAt`: the old name decoded to nil on every message.
struct ChatMessageDTO: Codable, Identifiable, Hashable {
    let id: String?
    let timestamp: String?
    let senderId: String?
    let senderName: String?
    let senderRole: String?
    let recipientId: String?
    let recipientName: String?
    let content: String?
    let read: Bool?
    /// `ChatAttachmentDTO`s — a photo or a voice note. Absent on older
    /// payloads, hence optional.
    let attachments: [ChatAttachmentDTO]?

    var attachmentList: [ChatAttachmentDTO] { attachments ?? [] }

    /// The text to show, or nil for an attachment-only message (the server
    /// allows a null content when attachments are present).
    var displayText: String? {
        guard let content, !content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return content
    }
}

/// Mirrors the backend `ChatAttachmentDTO` as it appears on a message. The
/// bytes are fetched from `/chat/attachments/{id}/download`, never from
/// `publicUrl`, which is not served to a patient.
struct ChatAttachmentDTO: Codable, Hashable {
    let id: String?
    let displayName: String?
    let contentType: String?
    let sizeBytes: Int64?
    /// `ChatAttachmentKind`: PHOTO or AUDIO today; kept a string so a kind
    /// this build does not know still decodes (and shows as a file).
    let kind: String?
    /// Audio length in seconds (1..90); null for a photo.
    let durationSeconds: Int?

    var kindEnum: ChatAttachmentKind { ChatAttachmentKind(wire: kind) }
}

enum ChatAttachmentKind: Equatable {
    case photo, audio, other

    init(wire: String?) {
        switch (wire ?? "").trimmingCharacters(in: .whitespaces).uppercased() {
        case "PHOTO": self = .photo
        case "AUDIO": self = .audio
        default: self = .other
        }
    }
}

/// Mirrors the backend `ChatMessageRequestDTO` / Android `SendChatMessageRequest`.
struct UploadedChatAttachment: Codable, Equatable {
    let storageKey: String
    let kind: String
    var durationSeconds: Int?
}

struct SendChatMessageRequest: Encodable {
    let recipientId: String
    let content: String
    var attachments: [UploadedChatAttachment]?
}

// MARK: - Referral Models

struct ReferralDTO: Codable, Identifiable {
    let id: String?
    private let legacyReferralDate: String?
    private let submittedAt: String?
    var referralDate: String? { submittedAt ?? legacyReferralDate }
    let status: String?
    private let legacyReason: String?
    private let referralReason: String?
    var reason: String? { referralReason ?? legacyReason }
    private let legacyFromDoctorName: String?
    private let referringProviderName: String?
    var fromDoctorName: String? { referringProviderName ?? legacyFromDoctorName }
    private let legacyToDoctorName: String?
    private let receivingProviderName: String?
    var toDoctorName: String? { receivingProviderName ?? legacyToDoctorName }
    private let legacyToSpecialty: String?
    private let targetSpecialty: String?
    var toSpecialty: String? { targetSpecialty ?? legacyToSpecialty }
    private let legacyToHospitalName: String?
    private let targetFacilityName: String?
    private let receivingHospitalName: String?
    private let targetDepartmentName: String?
    var toHospitalName: String? { targetFacilityName ?? receivingHospitalName ?? targetDepartmentName ?? legacyToHospitalName }
    let notes: String?
    let urgency: String?

    let referralType: String?
    let scheduledAppointmentAt: String?
    let appointmentLocation: String?

    enum CodingKeys: String, CodingKey {
        case referralType
        case scheduledAppointmentAt
        case appointmentLocation

        case id
        case legacyReferralDate = "referralDate"
        case submittedAt
        case status
        case legacyReason = "reason"
        case referralReason
        case legacyFromDoctorName = "fromDoctorName"
        case referringProviderName
        case legacyToDoctorName = "toDoctorName"
        case receivingProviderName
        case legacyToSpecialty = "toSpecialty"
        case targetSpecialty
        case legacyToHospitalName = "toHospitalName"
        case targetFacilityName
        case receivingHospitalName
        case targetDepartmentName
        case notes
        case urgency
    }
}

// MARK: - Treatment Plan Models

struct TreatmentPlanDTO: Codable, Identifiable {
    let id: String?
    private let legacyTitle: String?
    private let problemStatement: String?
    var title: String? { problemStatement ?? legacyTitle }
    private let legacyStartDate: String?
    private let timelineStartDate: String?
    var startDate: String? { timelineStartDate ?? legacyStartDate }
    private let legacyEndDate: String?
    private let timelineReviewDate: String?
    var endDate: String? { timelineReviewDate ?? legacyEndDate }
    let status: String?
    private let legacyGoals: String?
    private let therapeuticGoals: [String]?
    var goals: String? { therapeuticGoals?.joined(separator: "\n") ?? legacyGoals }
    let interventions: String?
    private let legacyDoctorName: String?
    private let authorStaffName: String?
    var doctorName: String? { authorStaffName ?? legacyDoctorName }
    let notes: String?

    let hospitalName: String?
    let timelineSummary: String?
    let followUpSummary: String?

    enum CodingKeys: String, CodingKey {
        case hospitalName
        case timelineSummary
        case followUpSummary

        case id
        case legacyTitle = "title"
        case problemStatement
        case legacyStartDate = "startDate"
        case timelineStartDate
        case legacyEndDate = "endDate"
        case timelineReviewDate
        case status
        case legacyGoals = "goals"
        case therapeuticGoals
        case interventions
        case legacyDoctorName = "doctorName"
        case authorStaffName
        case notes
    }
}

// MARK: - Immunization Models

struct ImmunizationDTO: Codable, Identifiable {
    let id: String?
    let vaccineName: String?
    let dateAdministered: String?
    let provider: String?
    let status: String?
}

// MARK: - Proxy / Family Access Models

struct ProxyResponse: Codable, Identifiable {
    let revocableByMe: Bool?
    let verifiedParentOrGuardian: Bool?
    let id: String?
    let grantorPatientId: String?
    let grantorName: String?
    let proxyUserId: String?
    let proxyUsername: String?
    let proxyDisplayName: String?
    let relationship: String?
    let status: String?
    let permissions: String?
    let expiresAt: String?
    let revokedAt: String?
    let notes: String?
    let createdAt: String?

    /// Convenience: split comma-separated permissions into an array for UI display
    var permissionsList: [String] {
        permissions?.split(separator: ",").map { String($0).trimmingCharacters(in: .whitespaces) } ?? []
    }
}

struct ProxyGrantRequest: Encodable {
    let proxyUsername: String
    let relationship: String
    let permissions: String // comma-separated: "VIEW_RECORDS,VIEW_APPOINTMENTS"
    let expiresAt: String?
    let notes: String?
}

// MARK: - Patient Payment

struct PatientPaymentRequest: Encodable {
    var mobileMoneyOperator: String? = nil
    let amount: Double
    let paymentMethod: String
    let transactionReference: String?
    let notes: String?
}
