import XCTest
@testable import MediHubPatient

final class ApprovedRecordCopyTests: XCTestCase {
    override func setUp() { super.setUp(); StubURLProtocol.reset() }
    override func tearDown() { StubURLProtocol.reset(); super.tearDown() }

    func testErrorPageLabelledAsPdfCannotBeExported() async {
        StubURLProtocol.contentType = "application/pdf"
        StubURLProtocol.responder = { _ in (200, Data("<html>Not available</html>".utf8)) }
        do {
            _ = try await ApprovedRecordCopy.download(id: UUID().uuidString, client: StubURLProtocol.client())
            XCTFail("An error page cannot be exported")
        } catch {
            XCTAssertEqual(StubURLProtocol.sent.count, 1)
        }
    }

    func testDownloadsOwnPdfAndRejectsRefusedBytes() async throws {
        let pdf = Data("%PDF-fixture".utf8)
        StubURLProtocol.contentType = "application/pdf"
        StubURLProtocol.responder = { request in
            (request.url?.path.hasSuffix("/me/patient/roi-requests/00000000-0000-4000-8000-000000000001/record.pdf") == true ? 200 : 404, pdf)
        }
        let client = StubURLProtocol.client()
        let file = try await ApprovedRecordCopy.download(id: "00000000-0000-4000-8000-000000000001", client: client)
        XCTAssertEqual(file.bytes, pdf)
        StubURLProtocol.responder = { _ in (403, pdf) }
        do {
            _ = try await ApprovedRecordCopy.download(id: "00000000-0000-4000-8000-000000000001", client: client)
            XCTFail("Refused bytes must never be offered for export")
        } catch {
            XCTAssertEqual(StubURLProtocol.sent.count, 2)
        }
    }
}
