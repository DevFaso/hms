import XCTest
@testable import MediHubPatient

final class HealthSummaryProjectionTests: XCTestCase {
    @MainActor
    func testHealthRecordTabsIncludeTheSecondLabAndMedicationPages() async {
        defer { StubURLProtocol.reset() }
        StubURLProtocol.responder = { request in
            guard let url = request.url else { return (404, Data()) }
            let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            if url.path.hasSuffix("/lab-results") {
                let offset = query.first { $0.name == "offset" }?.value
                let rows = offset == "0" ? (0..<50).map { ["id": "lab-\($0)"] } : [["id": "last-lab"]]
                return (200, StubURLProtocol.json(["success": true, "data": rows]))
            }
            if url.path.hasSuffix("/medications/page") {
                let second = query.contains(URLQueryItem(name: "page", value: "1"))
                return (200, StubURLProtocol.json(["success": true, "data": ["content": [
                    ["id": second ? "last-medication" : "first-medication"]], "totalPages": 2, "last": second]]))
            }
            return (404, Data())
        }
        let model = HealthRecordsViewModel(client: StubURLProtocol.client())
        await model.loadAll()
        XCTAssertEqual(model.labs.count, 51)
        XCTAssertEqual(model.labs.last?.id, "last-lab")
        XCTAssertEqual(model.medications.last?.id, "last-medication")
    }

    func testMergesConditionsAndKeepsEachNumberWithItsIssuingHospital() throws {
        let fixture = #"{"activeDiagnoses": [" Asthme "], "chronicConditions": ["asthme", "Diab\u00e8te", " "], "medicationTotal": 0, "profile": {"bloodType": "A+", "bloodGroup": {"confirmed": "B+", "confirmedHospitalName": "Site B"}, "hospitalRecords": [{"hospitalId": "a", "hospitalName": "Site A", "mrn": "A-01"}, {"hospitalId": "b", "hospitalName": "Site B", "mrn": "B-02"}, {"hospitalId": "c"}]}}"#
        let summary = try JSONDecoder().decode(HealthSummaryDTO.self, from: Data(fixture.utf8))
        XCTAssertEqual(summary.conditions, ["Asthme", "Diab\u{e8}te"])
        XCTAssertNil(summary.labResultTotal)
        XCTAssertEqual(summary.medicationTotal, 0)
        let profile = try XCTUnwrap(summary.profile)
        XCTAssertEqual(profile.confirmedGroup, "B+")
        XCTAssertNil(profile.conflictingGroup)
        XCTAssertEqual(profile.numberedRecords.compactMap { $0.hospitalName }, ["Site A", "Site B"])
        XCTAssertEqual(profile.numberedRecords.compactMap { $0.mrn }, ["A-01", "B-02"])
        let legacy = try JSONDecoder().decode(PatientProfileDTO.self, from: Data(#"{"bloodType":"A+"}"#.utf8))
        XCTAssertNil(legacy.confirmedGroup)
        XCTAssertEqual(legacy.declaredGroup, "A+")
    }

    func testTotalsSurviveDecodingIndependentlyOfThePreviewRows() throws {
        let fixture = #"{"recentLabResults":[],"currentMedications":[],"labResultTotal":121,"medicationTotal":31}"#
        let summary = try JSONDecoder().decode(HealthSummaryDTO.self, from: Data(fixture.utf8))
        let data = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(summary)) as? [String: Any])
        XCTAssertEqual(data["labResultTotal"] as? Int, 121)
        XCTAssertEqual(data["medicationTotal"] as? Int, 31)
    }
}
