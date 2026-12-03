import XCTest
@testable import MediHubPatient

final class VisitNotePresentationTests: XCTestCase {
    func testSignedAssessmentAndUnsignedFallback() throws {
        func visit(_ signedAt: String?) throws -> EncounterDTO {
            var note = ["assessment":"fixture assessment", "chiefComplaint":"fixture complaint"]
            note["signedAt"] = signedAt
            return try JSONDecoder().decode(EncounterDTO.self, from: JSONSerialization.data(withJSONObject:
                ["id":"visit", "appointmentReason":"booking", "note":note]))
        }
        let pending = try visit(nil)
        XCTAssertNil(pending.signedAssessment)
        XCTAssertEqual(pending.reason, "booking")
        let signed = try visit("2026-10-01")
        XCTAssertEqual(signed.signedAssessment, "fixture assessment")
        XCTAssertEqual(signed.reason, "fixture complaint")
    }
}
