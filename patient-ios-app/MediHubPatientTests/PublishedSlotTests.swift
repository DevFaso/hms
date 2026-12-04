import XCTest
@testable import MediHubPatient

final class PublishedSlotTests: XCTestCase {
    override func setUp() { super.setUp(); StubURLProtocol.reset() }
    override func tearDown() { StubURLProtocol.reset(); super.tearDown() }

    func testUsesPublishedSlotAndRetainsRequestIdentityForRetry() async throws {
        let client = StubURLProtocol.client()
        let date = Date()
        let query = SlotQuery(hospital: "hospital", department: "department", staff: "doctor", date: date)
        let row = ["slotId": "slot", "staffId": "doctor", "date": query.day, "startTime": "08:10:00", "endTime": "08:55:00"]
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json(["success": true, "data": [row]])) }
        let slots = try await query.load(client: client)
        let slot = try XCTUnwrap(slots.first)
        XCTAssertTrue(try XCTUnwrap(StubURLProtocol.sent.first).path.hasSuffix("/hospital/departments/department/slots"))
        for _ in 0..<2 {
            let request = slot.booking(requestId: "request", hospital: "hospital", department: "department", reason: "", notes: "")
            XCTAssertEqual(request.bookingRequestId, "request")
            XCTAssertEqual(request.staffId, "doctor")
            XCTAssertEqual(request.date, query.day)
            XCTAssertEqual(request.startTime, "08:10:00")
            XCTAssertEqual(request.endTime, "08:55:00")
        }
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json(["success": true, "data": []])) }
        let empty = try await SlotQuery(appointment: "visit", date: date).load(client: client)
        XCTAssertTrue(empty.isEmpty)
        XCTAssertTrue(try XCTUnwrap(StubURLProtocol.sent.last).path.hasSuffix("/appointments/visit/reschedule-slots"))
    }
}
