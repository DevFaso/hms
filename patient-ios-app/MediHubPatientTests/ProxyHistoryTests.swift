import XCTest
@testable import MediHubPatient

@MainActor
final class ProxyHistoryTests: XCTestCase {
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
