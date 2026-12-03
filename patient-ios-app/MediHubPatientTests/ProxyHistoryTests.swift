import XCTest
@testable import MediHubPatient

@MainActor
final class ProxyHistoryTests: XCTestCase {
    func testMedicationsAndInvoicesReadOlderScopedRowsAndDiscardPartialDataAfterRefusal() async {
        defer { StubURLProtocol.reset() }
        var refuseSecond = false
        StubURLProtocol.responder = { request in
            let url = request.url!
            let accepted = ["/grantor/medications/page", "/grantor/billing"].contains { url.path.hasSuffix($0) }
            guard accepted else { return (404, Data()) }
            let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            let second = query.contains(URLQueryItem(name: "page", value: "1"))
            if second && refuseSecond { return (403, StubURLProtocol.json(["message": "Accès retiré."])) }
            let rows = second ? [["id": "older"]] : (0..<50).map { ["id": "fixture-\($0)"] }
            return (200, StubURLProtocol.json(["success": true, "data": [
                "content": rows, "totalPages": 2, "totalElements": 51, "last": second]]))
        }
        let vm = ProxyDataViewModel(client: StubURLProtocol.client())
        await vm.load(patientId: "grantor", kind: .medications)
        XCTAssertEqual(vm.medications.count, 51)
        XCTAssertEqual(vm.medications.last?.id, "older")
        await vm.load(patientId: "grantor", kind: .billing)
        XCTAssertEqual(vm.invoices.count, 51)
        XCTAssertEqual(vm.invoices.last?.id, "older")
        XCTAssertTrue(vm.medications.isEmpty)
        refuseSecond = true
        await vm.load(patientId: "grantor", kind: .billing)
        XCTAssertTrue(vm.invoices.isEmpty)
        XCTAssertEqual(vm.errorMessage, "Accès retiré.")
    }

    func testRefusedSecondPatientClearsTheFirstPatientsAppointments() async {
        defer { StubURLProtocol.reset() }
        StubURLProtocol.responder = { request in
            if request.url?.path.hasSuffix("/first/appointments") == true {
                return (200, StubURLProtocol.json(["success": true, "data": [["id": "first-appointment"]]]))
            }
            return (403, Data())
        }
        let vm = ProxyDataViewModel(client: StubURLProtocol.client())
        await vm.load(patientId: "first", kind: .appointments)
        XCTAssertEqual(vm.appointments.first?.id, "first-appointment")
        await vm.load(patientId: "second", kind: .appointments)
        XCTAssertTrue(vm.appointments.isEmpty)
        XCTAssertNotNil(vm.errorMessage)
    }
}
