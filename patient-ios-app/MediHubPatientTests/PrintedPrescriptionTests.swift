import XCTest
@testable import MediHubPatient

final class PrintedPrescriptionTests: XCTestCase {
    override func setUp() { super.setUp(); StubURLProtocol.reset() }
    override func tearDown() { StubURLProtocol.reset(); super.tearDown() }

    func testRejectsAnInvalidIdentifierBeforeRequestingTheFile() async {
        do {
            _ = try await PrintedPrescription.download(id: "../other", client: StubURLProtocol.client())
            XCTFail("Expected an invalid identifier to be rejected")
        } catch {
            XCTAssertTrue(StubURLProtocol.sent.isEmpty)
        }
    }

    func testRejectsAnErrorPageLabelledAsPdf() async throws {
        StubURLProtocol.contentType = "application/pdf"
        StubURLProtocol.responder = { _ in (200, Data("<html>Error</html>".utf8)) }
        do {
            _ = try await PrintedPrescription.download(id: "43a79ea1-942b-496b-9743-8192b1fa8913", client: StubURLProtocol.client())
            XCTFail("An error page must not be offered as a prescription")
        } catch {
            XCTAssertEqual((error as NSError).code, NSFileReadCorruptFileError)
        }
    }

    func testDownloadsOwnPdfAndRejectsRefusedBytes() async throws {
        let pdf = Data("%PDF-fixture".utf8)
        StubURLProtocol.contentType = "application/pdf"
        StubURLProtocol.responder = { request in
            (request.url?.path.hasSuffix("/me/patient/prescriptions/43a79ea1-942b-496b-9743-8192b1fa8913/printed-copy") == true ? 200 : 404, pdf)
        }
        let client = StubURLProtocol.client()
        let file = try await PrintedPrescription.download(id: "43a79ea1-942b-496b-9743-8192b1fa8913", client: client)
        XCTAssertEqual(file.bytes, pdf)
        StubURLProtocol.responder = { _ in (403, pdf) }
        do {
            _ = try await PrintedPrescription.download(id: "43a79ea1-942b-496b-9743-8192b1fa8913", client: client)
            XCTFail("Refused bytes must never be offered for export")
        } catch {
            XCTAssertEqual(StubURLProtocol.sent.count, 2)
        }
    }
}
