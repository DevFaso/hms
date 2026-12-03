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

final class PatientVisitDocumentTests: XCTestCase {
    override func tearDown() {
        StubURLProtocol.reset()
        super.tearDown()
    }

    func testSelectedEncounterReturnsItsServerProjectedDocumentWhileAnotherNoteIsPending() async throws {
        StubURLProtocol.responder = { _ in
            (200, StubURLProtocol.json(["encounterId": "visit-a", "pendingSignature": true,
                                       "clinicalAssessment": "Signed assessment"]))
        }
        let doc = try await PatientVisitDocument.load(id: "visit-a", client: StubURLProtocol.client())
        XCTAssertEqual(doc.clinicalAssessment, "Signed assessment")
        XCTAssertEqual(doc.pendingSignature, true)
        XCTAssertEqual(StubURLProtocol.sent.last?.path.hasSuffix("/encounters/visit-a/avs"), true)
    }

    func testDocumentForAnotherEncounterIsRejected() async {
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json(["encounterId": "visit-b"])) }
        do {
            _ = try await PatientVisitDocument.load(id: "visit-a", client: StubURLProtocol.client())
            XCTFail("Expected the selected encounter to be checked")
        } catch {
            XCTAssertEqual((error as? URLError)?.code, .badServerResponse)
        }
    }
}
