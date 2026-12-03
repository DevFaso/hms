import XCTest
@testable import MediHubPatient

final class SharingRightsTests: XCTestCase {
    @MainActor
    func testSharingFormUsesThePermissionForTheRequestedDirection() throws {
        for (close, reopen) in [(false, false), (true, false), (true, true)] {
            let data = try JSONSerialization.data(withJSONObject: [
                "id": "fixture", "portalRights": ["closeSharing": close, "reopenSharing": reopen]
            ])
            let profile = try JSONDecoder().decode(SharingPrivacyViewModel.SharingProfile.self, from: data)
            let rights = try XCTUnwrap(profile.portalRights)
            XCTAssertEqual(rights.canChange(optedOut: false), close)
            XCTAssertEqual(rights.canChange(optedOut: true), reopen)
            let vm = SharingPrivacyViewModel()
            vm.rights = rights
            vm.openOptOutForm()
            XCTAssertEqual(vm.showOptOutForm, close)
        }
    }
}
