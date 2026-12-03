import XCTest
@testable import MediHubPatient

@MainActor
final class OutgoingAttachmentTests: XCTestCase {
    func testRefusedUploadShowsErrorWithoutPostingChatMessage() async {
        StubURLProtocol.reset()
        defer { StubURLProtocol.reset() }
        StubURLProtocol.responder = { _ in (403, StubURLProtocol.json(["message": "Refus"])) }
        let vm = MessageThreadViewModel(otherUserId: "clinician", client: StubURLProtocol.client())
        await vm.uploadPhoto { Data([0xFF, 0xD8, 0xFF, 0xE0]) }
        XCTAssertNotNil(vm.errorMessage)
        await vm.send()
        XCTAssertTrue(vm.pending.isEmpty)
        XCTAssertTrue(vm.messages.isEmpty)
        XCTAssertEqual(StubURLProtocol.sent.count, 1)
        XCTAssertTrue(StubURLProtocol.sent.first?.path.hasSuffix("/files/chat-attachments") == true)
    }

    func testSuccessfulUploadCanBeRetriedAfterARefusedMessage() async {
        StubURLProtocol.reset()
        defer { StubURLProtocol.reset() }
        let descriptor = ["storageKey": "/uploads/chat-attachments/fixture.jpg", "kind": "PHOTO"]
        StubURLProtocol.responder = { request in
            if request.url?.path.hasSuffix("/files/chat-attachments") == true {
                return (200, StubURLProtocol.json(descriptor))
            }
            return (403, StubURLProtocol.json(["message": "Refus"]))
        }
        let vm = MessageThreadViewModel(otherUserId: "clinician", client: StubURLProtocol.client())
        await vm.uploadPhoto { Data([0xFF, 0xD8, 0xFF, 0xE0]) }
        await vm.send()
        XCTAssertEqual(vm.pending.first?.storageKey, descriptor["storageKey"])
        XCTAssertTrue(vm.messages.isEmpty)
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json(["id": "message"])) }
        await vm.send()
        XCTAssertTrue(vm.pending.isEmpty)
        XCTAssertEqual(vm.messages.first?.id, "message")
        XCTAssertEqual(StubURLProtocol.sent.filter { $0.path.hasSuffix("/files/chat-attachments") }.count, 1)
    }

    func testVoiceMemoRequiresDurationAndLinksUploadedAudio() async {
        StubURLProtocol.reset()
        defer { StubURLProtocol.reset() }
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json([
            "storageKey": "/uploads/chat-attachments/fixture.m4a", "kind": "AUDIO", "durationSeconds": 19
        ])) }
        let vm = MessageThreadViewModel(otherUserId: "clinician", client: StubURLProtocol.client())
        await vm.uploadMemo(Data([1]), seconds: 91)
        XCTAssertTrue(StubURLProtocol.sent.isEmpty)
        await vm.uploadMemo(Data([1]), seconds: 19)
        XCTAssertEqual(vm.pending.first?.durationSeconds, 19)
        XCTAssertTrue(StubURLProtocol.sent.first?.bodyText.contains("durationSeconds") == true)
    }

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
