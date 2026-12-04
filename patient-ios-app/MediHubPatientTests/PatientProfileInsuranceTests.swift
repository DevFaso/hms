import XCTest
@testable import MediHubPatient

final class PatientProfileInsuranceTests: XCTestCase {
    func testProfileDiscardsRetiredInsuranceFields() throws {
        let keys = ["insuranceProvider", "insurancePolicyNumber", "insuranceGroupNumber",
                    "insurancePlanType", "insuranceMemberId", "insurancePlan"]
        var input: [String: Any] = ["firstName": "Camille", "allergies": []]
        for key in keys { input[key] = "Fictif" }
        let data = try JSONSerialization.data(withJSONObject: input)
        let profile = try JSONDecoder().decode(PatientProfileDTO.self, from: data)
        let encoded = try JSONEncoder().encode(profile)
        let fields = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        XCTAssertEqual(fields["firstName"] as? String, "Camille")
        for key in keys { XCTAssertNil(fields[key], key) }
    }
}
