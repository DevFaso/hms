import XCTest
@testable import MediHubPatient

final class MedicationSafetyWireTests: XCTestCase {
    func testPatientMedicationRetainsAsNeededIntervalAndRefillDecision() throws {
        let wire = Data(#"{"id":"sample","asNeeded":true,"prnMinIntervalHours":6,"refillable":false,"refillBlockedReason":"CONTROLLED","refillProviderNotes":"fixture"}"#.utf8)
        let medication = try JSONDecoder().decode(MedicationDTO.self, from: wire)
        let data = try JSONEncoder().encode(medication)
        let fields = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String:Any])
        XCTAssertEqual(fields["asNeeded"] as? Bool, true)
        XCTAssertEqual(fields["prnMinIntervalHours"] as? Int, 6)
        XCTAssertEqual(fields["refillable"] as? Bool, false)
        XCTAssertEqual(fields["refillBlockedReason"] as? String, "CONTROLLED")
        XCTAssertEqual(fields["refillProviderNotes"] as? String, "fixture")
    }
}
