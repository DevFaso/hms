import Foundation

// MARK: - Accounting of disclosures (matches DisclosureAccountingDTO / AccessLogEntryDTO)

/// One access or disclosure of the patient's record, classified from the
/// patient's point of view (`DisclosureCategory` on the backend). Dates are
/// kept as the wire strings and formatted by the view.
struct DisclosureEntryDTO: Decodable, Identifiable {
    let rawId: String?
    let actor: String?
    let eventType: String?
    let entityType: String?
    let resourceId: String?
    let description: String?
    let status: String?
    let timestamp: String?
    let actorRole: String?
    let hospitalName: String?
    /// EMERGENCY_ACCESS, TREATMENT_ACCESS, SHARED_WITH_PROVIDER, INSURANCE, COPY_RELEASED, IDENTITY_CHANGE,
    /// RELEASED_TO_FAMILY, FAMILY_ACCESS.
    let category: String?
    /// True when the record went to someone outside the treating team.
    let externalDisclosure: Bool?
    /// On a result released to the family: who received it, and how they
    /// are related to the patient (PARENT, LEGAL_GUARDIAN). Absent elsewhere.
    let recipientName: String?
    let recipientRelationship: String?
    /// The category of the released result (HIV), never its value.
    let resultCategory: String?
    /// On a family-access read: the part of the record opened (MEDICATIONS, RECORDS, …).
    let accessedSection: String?
    /// On a family-access read: the patient's own grant it was made under,
    /// as it stands today (ACTIVE, EXPIRED, REVOKED), when it was given and
    /// when it was withdrawn or ended.
    let grantStatus: String?
    let grantGivenAt: String?
    let grantEndedAt: String?
    let grantVerifiedParentOrGuardian: Bool?
    let grantGivenAtDesk: Bool?

    /// Audit ids are UUIDs; a row without one still needs a stable identity for the list.
    var id: String { rawId ?? "\(actor ?? "")|\(timestamp ?? "")|\(category ?? "")" }

    enum CodingKeys: String, CodingKey {
        case rawId = "id"
        case actor, eventType, entityType, resourceId, description, status, timestamp
        case actorRole, hospitalName, category, externalDisclosure
        case recipientName, recipientRelationship, resultCategory, accessedSection
        case grantStatus, grantGivenAt, grantEndedAt, grantVerifiedParentOrGuardian, grantGivenAtDesk
    }
}

/// A page of entries plus the counts across the whole window, so the two rows
/// that matter (an emergency override, a release elsewhere) lead the page
/// instead of hiding under months of routine chart opens.
struct DisclosureAccountingDTO: Decodable {
    let from: String?
    let to: String?
    let countsByCategory: [String: Int]?
    let totalEvents: Int?
    let externalDisclosures: Int?
    let entries: [DisclosureEntryDTO]?
    let totalPages: Int?
    let page: Int?
}

// MARK: - Record-sharing opt-out (matches RecordSharingOptOutDTO, bare DTO on the wire)

struct RecordSharingOptOutDTO: Decodable {
    let patientId: String?
    let inForce: Bool?
    let optedOutAt: String?
    let reason: String?
    let revokedAt: String?
}

/// Body of `POST /patients/{id}/record-sharing/opt-out`; the reason is never required (max 1000).
struct OptOutRequest: Encodable {
    let reason: String?
}
