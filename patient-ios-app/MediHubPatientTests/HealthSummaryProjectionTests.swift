import XCTest
@testable import MediHubPatient

final class HealthSummaryProjectionTests: XCTestCase {
    func testTotalsSurviveDecodingIndependentlyOfThePreviewRows() throws {
        let fixture = #"{"recentLabResults":[],"currentMedications":[],"labResultTotal":121,"medicationTotal":31}"#
        let summary = try JSONDecoder().decode(HealthSummaryDTO.self, from: Data(fixture.utf8))
        let data = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(summary)) as? [String: Any])
        XCTAssertEqual(data["labResultTotal"] as? Int, 121)
        XCTAssertEqual(data["medicationTotal"] as? Int, 31)
    }
}
