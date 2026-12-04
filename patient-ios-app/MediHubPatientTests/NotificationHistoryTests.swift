import XCTest
@testable import MediHubPatient

@MainActor
final class NotificationHistoryTests: XCTestCase {
    private func stubHistory(refuseOlderPage: Bool) {
        StubURLProtocol.reset()
        StubURLProtocol.responder = { request in
            if request.url?.path.hasSuffix("/unread-count") == true {
                return (200, StubURLProtocol.json(["success": true, "data": ["unreadCount": 17]]))
            }
            let query = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems
            let index = Int(query?.first { $0.name == "page" }?.value ?? "") ?? 0
            if refuseOlderPage && index == 1 {
                return (403, StubURLProtocol.json(["message": "Accès refusé"]))
            }
            return (200, StubURLProtocol.json(["content": [["id": "n\(index)", "read": false]],
                                               "number": index, "size": 1, "totalElements": 2,
                                               "totalPages": 2, "last": index == 1]))
        }
    }

    func testShowsNotificationFromOlderPage() async {
        stubHistory(refuseOlderPage: false)
        defer { StubURLProtocol.reset() }
        let vm = NotificationsViewModel(client: StubURLProtocol.client())
        await vm.load()
        XCTAssertEqual(vm.unreadCount, 17)
        XCTAssertEqual(vm.notifications.compactMap(\.id), ["n0", "n1"])
    }

    func testKnownClinicalNotificationsOpenTheCorrespondingPatientPage() {
        let destinations: [String: DashboardView.DashboardDestination] = [
            "LAB_RESULT": .labResults, "APPOINTMENT_REMINDER": .appointments,
            "PRENATAL_REMINDER": .appointments, "MEDICATION_REFILL": .medications,
            "PHARMACY_EVENT": .medications, "DISCHARGE_SUMMARY": .visitSummaries,
            "BREAK_GLASS_OPT_OUT_OVERRIDE": .sharingPrivacy
        ]
        for (type, destination) in destinations {
            XCTAssertEqual(DashboardView.notificationDestination(type), destination)
        }
        XCTAssertNil(DashboardView.notificationDestination("UNKNOWN"))
    }

    func testUnreadFilterIsSentOnEveryPage() async {
        stubHistory(refuseOlderPage: false)
        defer { StubURLProtocol.reset() }
        let vm = NotificationsViewModel(client: StubURLProtocol.client())
        vm.unreadOnly = true
        await vm.load()
        let filters = StubURLProtocol.sent.filter { !$0.path.hasSuffix("/unread-count") }.map { request in
            URLComponents(url: request.url, resolvingAgainstBaseURL: false)?
                .queryItems?.first { $0.name == "read" }?.value
        }
        XCTAssertEqual(filters, ["false", "false"])
    }

    func testSecondPageRefusalClearsPreviouslyLoadedHistory() async {
        defer { StubURLProtocol.reset() }
        let vm = NotificationsViewModel(client: StubURLProtocol.client())
        stubHistory(refuseOlderPage: false)
        await vm.load()
        XCTAssertFalse(vm.notifications.isEmpty)
        stubHistory(refuseOlderPage: true)
        await vm.load()
        XCTAssertTrue(vm.notifications.isEmpty)
        XCTAssertNotNil(vm.errorMessage)
    }
}
