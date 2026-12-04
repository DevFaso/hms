import XCTest
@testable import MediHubPatient

final class PatientImagingTests: XCTestCase {
    func testImagingCodesAndTimestampsArePatientFacing() {
        XCTAssertEqual(imagingCode("ULTRASOUND"), "imaging_code_ultrasound".localized)
        XCTAssertEqual(imagingCode("LEFT"), "imaging_code_left".localized)
        XCTAssertNil(imagingCode("NOT_APPLICABLE"))
        XCTAssertNil(imagingCode("NEW_CODE"))
        let timestamp = "2026-09-21T10:15:00Z"
        XCTAssertNotNil(RecordDateTime.display(timestamp))
        XCTAssertNotEqual(RecordDateTime.display(timestamp), timestamp)
        XCTAssertNil(RecordDateTime.display("invalid"))
    }

    override func tearDown() {
        StubURLProtocol.reset()
        super.tearDown()
    }

    func testReleasedStudyAndWithdrawnImage() async throws {
        StubURLProtocol.reset()
        StubURLProtocol.responder = { request in
            guard request.url?.path.hasSuffix("/me/patient/imaging") == true else { return (403, Data()) }
            return (200, StubURLProtocol.json(["success": true, "data": [
                ["imagingOrderId": "study", "reports": [["id": "r", "reportStatus": "FINAL", "findings": "fictional"]],
                 "images": [["id": "i", "contentType": "image/jpeg"]]]
            ]]))
        }
        let service = PatientImagingService(client: StubURLProtocol.client())
        let studies = try await service.studies()
        let study = try XCTUnwrap(studies.first)
        XCTAssertEqual(study.reports.first?.findings, "fictional")
        let image = try XCTUnwrap(study.images.first)
        do {
            _ = try await service.image(id: image.id)
            XCTFail("Opening a withdrawn image must fail")
        } catch {
            XCTAssertEqual(StubURLProtocol.sent.count, 2)
            XCTAssertTrue(StubURLProtocol.sent.last?.path.hasSuffix("/me/patient/imaging/images/i/content") == true)
        }
    }
    func testProxyStudyAndWithdrawnImageStayInGrantorScope() async throws {
        StubURLProtocol.reset()
        StubURLProtocol.responder = { request in
            guard request.url?.path.hasSuffix("/me/patient/proxy-access/00000000-0000-4000-8000-000000000001/imaging") == true else { return (403, Data()) }
            return (200, StubURLProtocol.json(["success": true, "data": [
                ["imagingOrderId": "study", "reports": [["id": "r", "reportStatus": "FINAL", "findings": "fictional"]],
                 "images": [["id": "i", "contentType": "image/jpeg"]]]
            ]]))
        }
        let service = PatientImagingService(client: StubURLProtocol.client(),
            proxyPatientId: try XCTUnwrap(UUID(uuidString: "00000000-0000-4000-8000-000000000001")))
        let studies = try await service.studies()
        let study = try XCTUnwrap(studies.first)
        XCTAssertEqual(study.reports.first?.findings, "fictional")
        let image = try XCTUnwrap(study.images.first)
        do {
            _ = try await service.image(id: image.id)
            XCTFail("Opening a withdrawn image must fail")
        } catch {
            XCTAssertEqual(StubURLProtocol.sent.count, 2)
            XCTAssertTrue(StubURLProtocol.sent.last?.path.hasSuffix("/me/patient/proxy-access/00000000-0000-4000-8000-000000000001/imaging/images/i/content") == true)
        }
    }
}
