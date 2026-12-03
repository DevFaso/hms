import XCTest
@testable import MediHubPatient

@MainActor
final class OutgoingAttachmentTests: XCTestCase {
    func testPhotoAloneIsSentOnlyToTheOpenConversation() async {
        StubURLProtocol.reset()
        defer { StubURLProtocol.reset() }
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json(["id": "sent"])) }
        let vm = MessageThreadViewModel(otherUserId: "clinician", client: StubURLProtocol.client())
        vm.pending = [UploadedChatAttachment(storageKey: "/uploads/chat-attachments/fixture.jpg", kind: "PHOTO")]
        await vm.send()
        XCTAssertEqual(StubURLProtocol.sent.last?.bodyJSON?["recipientId"] as? String, "clinician")
        let items = StubURLProtocol.sent.last?.bodyJSON?["attachments"] as? [[String: String]]
        XCTAssertEqual(items?.first?["storageKey"], "/uploads/chat-attachments/fixture.jpg")
        XCTAssertTrue(vm.pending.isEmpty)
    }
}
