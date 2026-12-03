import XCTest
@testable import MediHubPatient

final class PrintedPrescriptionTests: XCTestCase {
    override func setUp() { super.setUp(); StubURLProtocol.reset() }
    override func tearDown() { StubURLProtocol.reset(); super.tearDown() }

    func testRejectsAnErrorPageLabelledAsPdf() async throws {
        StubURLProtocol.contentType = "application/pdf"
        StubURLProtocol.responder = { _ in (200, Data("<html>Error</html>".utf8)) }
        do {
            _ = try await PrintedPrescription.download(id: "sample", client: StubURLProtocol.client())
            XCTFail("An error page must not be offered as a prescription")
        } catch {
            XCTAssertEqual((error as NSError).code, NSFileReadCorruptFileError)
        }
    }

    func testDownloadsOwnPdfAndRejectsRefusedBytes() async throws {
        let pdf = Data("%PDF-fixture".utf8)
        StubURLProtocol.contentType = "application/pdf"
        StubURLProtocol.responder = { request in
            (request.url?.path.hasSuffix("/me/patient/prescriptions/sample/printed-copy") == true ? 200 : 404, pdf)
        }
        let client = StubURLProtocol.client()
        let file = try await PrintedPrescription.download(id: "sample", client: client)
        XCTAssertEqual(file.bytes, pdf)
        StubURLProtocol.responder = { _ in (403, pdf) }
        do {
            _ = try await PrintedPrescription.download(id: "sample", client: client)
            XCTFail("Refused bytes must never be offered for export")
        } catch {
            XCTAssertEqual(StubURLProtocol.sent.count, 2)
        }
    }
}
