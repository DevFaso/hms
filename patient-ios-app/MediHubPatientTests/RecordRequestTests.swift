import XCTest
@testable import MediHubPatient

final class RecordRequestTests: XCTestCase {
    override func tearDown() {
        StubURLProtocol.reset()
        super.tearDown()
    }

    func testRawHistoryAndCorrectionRequest() async throws {
        StubURLProtocol.reset()
        let row: [String: Any] = ["id":"fixture", "status":"FULFILLED", "requestedOn":"2026-11-01",
                                  "decisionNote":"fixture decision", "copyDownloadable":false]
        StubURLProtocol.responder = { request in
            if request.httpMethod == "GET" {
                return (200, try! JSONSerialization.data(withJSONObject: [row]))
            }
            return (201, StubURLProtocol.json(row))
        }
        let service = PatientRecordService(client: StubURLProtocol.client())
        let history = try await service.history()
        XCTAssertEqual(history.first?.copyDownloadable, false)
        XCTAssertEqual(history.first?.decisionNote, "fixture decision")
        XCTAssertNil(NewPatientRecordRequest(hospital: "a", kind: "CORRECTION", reason: "reason", description: " "))
        let copy = NewPatientRecordRequest(hospital: "a", kind: "COPY", reason: "reason", description: "detail")
        XCTAssertEqual(copy?.scopeDescription, "FULL_RECORD")
        let correction = try XCTUnwrap(NewPatientRecordRequest(hospital: "b", kind: "CORRECTION", reason: " reason ", description: " detail "))
        _ = try await service.submit(correction)
        XCTAssertEqual(StubURLProtocol.sent.last?.bodyJSON as? [String: String],
                       ["hospitalId":"b", "requestKind":"CORRECTION", "purpose":"reason", "scopeDescription":"detail"])
        XCTAssertTrue(StubURLProtocol.sent.allSatisfy { $0.path.hasSuffix("/me/patient/roi-requests") })
    }
}
