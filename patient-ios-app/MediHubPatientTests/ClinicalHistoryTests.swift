import XCTest
@testable import MediHubPatient

@MainActor
final class ClinicalHistoryTests: XCTestCase {
    func testReadsOlderPlansAndProjectedReferralFields() async {
        defer { StubURLProtocol.reset() }
        StubURLProtocol.responder = { request in
            let url = request.url!
            let data: Any
            if url.path.hasSuffix("/treatment-plans") {
                let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
                let second = items?.contains(URLQueryItem(name: "page", value: "1")) == true
                let rows = second ? [["id": "older", "problemStatement": "Fixture plan"]]
                                  : (0..<50).map { ["id": "plan-\($0)"] }
                data = ["content": rows, "totalPages": 2, "totalElements": 51, "last": second]
            } else if url.path.hasSuffix("/referrals") {
                data = [["id": "ref", "referralReason": "Fixture reason", "targetFacilityName": "Fixture site"]]
            } else if url.path.hasSuffix("/health-summary") {
                data = [String: String]()
            } else {
                data = [String]()
            }
            return (200, StubURLProtocol.json(["success": true, "data": data]))
        }
        let model = HealthRecordsViewModel(client: StubURLProtocol.client())
        await model.loadAll()
        XCTAssertEqual(model.treatmentPlans.count, 51)
        XCTAssertEqual(model.treatmentPlans.last?.title, "Fixture plan")
        XCTAssertEqual(model.referrals.first?.reason, "Fixture reason")
        XCTAssertEqual(model.referrals.first?.toHospitalName, "Fixture site")
    }
}
