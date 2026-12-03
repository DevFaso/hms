import XCTest
@testable import MediHubPatient

final class PatientProfileFieldsTests: XCTestCase {
    func testSelfReportedEthnicitySurvivesReadingThePatientProfile() throws {
        let fixture = StubURLProtocol.json(["ethnicity": "Exemple", "allergies": []])
        let profile = try JSONDecoder().decode(PatientProfileDTO.self, from: fixture)
        let encoded = try JSONEncoder().encode(profile)
        let fields = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        XCTAssertEqual(fields["ethnicity"] as? String, "Exemple")
    }
}
