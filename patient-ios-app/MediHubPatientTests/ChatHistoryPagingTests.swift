import XCTest
@testable import MediHubPatient

final class ChatHistoryPagingTests: XCTestCase {
    override func tearDown() {
        StubURLProtocol.reset()
        super.tearDown()
    }

    private func simulateMessages(refusedPage: Int? = nil) {
        StubURLProtocol.responder = { request in
            let items = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems ?? []
            func number(_ key: String, _ fallback: Int) -> Int {
                Int(items.first { $0.name == key }?.value ?? "") ?? fallback
            }
            let page = number("page", 0)
            if page == refusedPage { return (403, StubURLProtocol.json(["message": "Refus"])) }
            let size = number("size", 20)
            let start = min(page * size, 121)
            let end = min(start + size, 121)
            let rows = (start..<end).map { ["id": "m\($0)"] }
            return (200, try! JSONSerialization.data(withJSONObject: rows))
        }
    }

    func testOlderMessagesAreReturnedInServerOrder() async throws {
        simulateMessages()
        let rows: [ChatMessageDTO] = try await StubURLProtocol.client().chatRows(
            APIEndpoints.chatHistory(userId: "patient", otherUserId: "clinician")
        )
        XCTAssertEqual(rows.count, 121)
        XCTAssertEqual(rows.last?.id, "m120")
    }

    func testRefusedSecondPageFailsTheHistoryRequest() async {
        simulateMessages(refusedPage: 1)
        do {
            let _: [ChatMessageDTO] = try await StubURLProtocol.client().chatRows(
                APIEndpoints.chatHistory(userId: "patient", otherUserId: "clinician")
            )
            XCTFail("The second page was refused")
        } catch {
            XCTAssertEqual(StubURLProtocol.sent.count, 2)
        }
    }
}
