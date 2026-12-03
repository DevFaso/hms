import XCTest
@testable import MediHubPatient

final class VisitSignatureWireTests: XCTestCase {
    func testBothServerSignatureFlagsSurviveDecoding() throws {
        let visit = try JSONDecoder().decode(EncounterDTO.self, from: Data(#"{"id":"visit","notePendingSignature":true}"#.utf8))
        let discharge = try JSONDecoder().decode(AfterVisitSummaryDTO.self, from: Data(#"{"id":"summary","pendingSignature":true}"#.utf8))
        let v = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(visit)) as? [String: Any])
        let s = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(discharge)) as? [String: Any])
        XCTAssertEqual(v["notePendingSignature"] as? Bool, true)
        XCTAssertEqual(s["pendingSignature"] as? Bool, true)
    }
}
