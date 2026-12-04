import XCTest
@testable import MediHubPatient

final class AvatarRemovalTests: XCTestCase {
    @MainActor
    func testConfirmedRemovalClearsProfileAndSharedAvatarAndRefusalPreservesBoth() async throws {
        StubURLProtocol.reset()
        let prior = ProfileImageManager.shared.profileImageUrl
        defer { ProfileImageManager.shared.update(url: prior); StubURLProtocol.reset() }
        let photo = "/fixtures/avatar.png"
        var removeAllowed = false
        StubURLProtocol.responder = { request in
            if request.httpMethod == "GET" {
                return (200, StubURLProtocol.json(["success":true, "data":["profileImageUrl":photo, "allergies":[]]]))
            }
            guard request.httpMethod == "DELETE", request.url?.path.hasSuffix("/files/profile-image") == true
            else { return (404, Data()) }
            return (removeAllowed ? 200 : 403, StubURLProtocol.json(["message":"fixture"]))
        }
        let vm = ProfileViewModel(client: StubURLProtocol.client())
        await vm.load()
        await vm.removePhoto()
        XCTAssertEqual(vm.profile?.profileImageUrl, photo)
        XCTAssertEqual(ProfileImageManager.shared.profileImageUrl, photo)
        XCTAssertNotNil(vm.errorMessage)
        removeAllowed = true
        await vm.removePhoto()
        XCTAssertNotNil(vm.profile)
        XCTAssertNil(vm.profile?.profileImageUrl)
        XCTAssertNil(ProfileImageManager.shared.profileImageUrl)
        XCTAssertEqual(StubURLProtocol.sent.map { $0.method }, ["GET", "DELETE", "DELETE"])
    }
}
