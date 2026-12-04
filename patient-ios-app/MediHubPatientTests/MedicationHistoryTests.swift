import XCTest
@testable import MediHubPatient

final class MedicationHistoryTests: XCTestCase {
    override func tearDown() { StubURLProtocol.reset(); super.tearDown() }

    func testOlderMedicationAndRefillRemainReachable() async throws {
        StubURLProtocol.reset()
        StubURLProtocol.responder = { request in
            guard let url = request.url,
                  url.path.hasSuffix("/medications/page") || url.path.hasSuffix("/refills"),
                  let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
            else { return (404, Data()) }
            let second = query.contains(URLQueryItem(name: "page", value: "1"))
            let rows = (second ? [51] : Array(1...50)).map { ["id":String($0), "asNeeded":true,
                "prnMinIntervalHours":6, "refillable":false, "refillBlockedReason":"CONTROLLED",
                "refillRequestStatus":"PAUSED", "refillProviderNotes":"fixture"] as [String:Any] }
            return (200, StubURLProtocol.json(["success":true, "data":["number":second ? 1 : 0, "totalPages":2, "content":rows]]))
        }
        let client = StubURLProtocol.client()
        let meds = try await MedicationHistory.medications(client: client)
        XCTAssertEqual(meds.compactMap { $0.id }, (1...51).map { String($0) })
        XCTAssertEqual(meds.last?.prnMinIntervalHours, 6)
        XCTAssertEqual(meds.last?.refillBlockedReason, "CONTROLLED")
        XCTAssertEqual(meds.last?.refillProviderNotes, "fixture")
        let refills = try await MedicationHistory.refills(client: client)
        XCTAssertEqual(refills.compactMap { $0.id }, (1...51).map { String($0) })
    }
}
