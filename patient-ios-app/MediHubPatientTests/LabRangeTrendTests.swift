import XCTest
@testable import MediHubPatient

/// The reference-range bar and the trend of a lab result: which results get
/// a bar, which points a trend keeps, and that a unit is never mixed.
final class LabRangeTrendTests: XCTestCase {

    override func tearDown() { StubURLProtocol.reset(); super.tearDown() }

    private func row(
        id: String,
        code: String? = "GLU",
        value: String? = "5.2",
        unit: String? = "mmol/L",
        range: String? = "3.9 - 6.1 mmol/L",
        status: String = "NORMAL",
        released: Bool = true,
        collected: String? = nil,
        resulted: String? = "2026-11-25T09:00:00",
        unitMismatch: Bool? = nil
    ) throws -> LabResultDTO {
        var json: [String: Any] = ["id": id, "status": status, "released": released]
        json["testCode"] = code
        json["value"] = value
        json["unit"] = unit
        json["referenceRange"] = range
        json["collectedAt"] = collected
        json["resultedAt"] = resulted
        json["unitMismatch"] = unitMismatch
        return try JSONDecoder().decode(LabResultDTO.self, from: JSONSerialization.data(withJSONObject: json))
    }

    // MARK: - A plain number

    func testOnlyAPlainNumberIsANumber() {
        XCTAssertEqual(LabNumber.parse("7.9"), 7.9)
        XCTAssertEqual(LabNumber.parse(" 7,9 "), 7.9)
        XCTAssertEqual(LabNumber.parse("-0.5"), -0.5)
        XCTAssertEqual(LabNumber.parse("140"), 140)
        for text in ["<0.5", ">1", "1:160", "Négatif", "Positive", "7.9 mmol/L", "1 000", "", "  ", ".5", "5.", "1e3", "NaN"] {
            XCTAssertNil(LabNumber.parse(text), text)
        }
        XCTAssertNil(LabNumber.parse(nil))
    }

    // MARK: - The reference range as numbers

    /// The three shapes `PatientLabResultGrade.formatReferenceRange` writes.
    func testTheServersRangeTextsAreReadBack() {
        XCTAssertEqual(LabReferenceBounds.parse("3.9 - 6.1 mmol/L"),
                       LabReferenceBounds(low: 3.9, high: 6.1, unit: "mmol/L"))
        XCTAssertEqual(LabReferenceBounds.parse("12 - 16"), LabReferenceBounds(low: 12, high: 16, unit: nil))
        XCTAssertEqual(LabReferenceBounds.parse(">= 40 mg/dL"), LabReferenceBounds(low: 40, high: nil, unit: "mg/dL"))
        XCTAssertEqual(LabReferenceBounds.parse("<= 5"), LabReferenceBounds(low: nil, high: 5, unit: nil))
        XCTAssertEqual(LabReferenceBounds.parse("< 5 %"), LabReferenceBounds(low: nil, high: 5, unit: "%"))
        XCTAssertEqual(LabReferenceBounds.parse("> 0,5"), LabReferenceBounds(low: 0.5, high: nil, unit: nil))
        XCTAssertEqual(LabReferenceBounds.parse("-5 - -1"), LabReferenceBounds(low: -5, high: -1, unit: nil))
        XCTAssertEqual(LabReferenceBounds.parse("0 - 0.4 10^3/uL"),
                       LabReferenceBounds(low: 0, high: 0.4, unit: "10^3/uL"))
    }

    func testAQualitativeRangeHasNoLimits() {
        for text in ["Négatif", "Negative", "Non réactif", "", "  ", "6.1 - 3.9", "3.9 -", "abc - def", "see report"] {
            XCTAssertNil(LabReferenceBounds.parse(text), text)
        }
        XCTAssertNil(LabReferenceBounds.parse(nil))
    }

    // MARK: - The bar

    func testATwoSidedRangePutsTheBandInTheMiddleHalf() throws {
        let bar = try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: 5))
        XCTAssertEqual(bar.bandStart, 0.25, accuracy: 1e-9)
        XCTAssertEqual(bar.bandEnd, 0.75, accuracy: 1e-9)
        XCTAssertEqual(bar.marker, 0.5, accuracy: 1e-9)
        XCTAssertFalse(bar.openLow)
        XCTAssertFalse(bar.openHigh)
    }

    func testAValueOutsideTheRangeSitsOutsideTheBandAndFarOnesArePinnedToTheEdge() throws {
        let low = try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: 3.5))
        XCTAssertLessThan(low.marker, low.bandStart)
        XCTAssertGreaterThan(low.marker, 0)
        let high = try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: 6.5))
        XCTAssertGreaterThan(high.marker, high.bandEnd)
        XCTAssertEqual(try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: 400)).marker, 1)
        XCTAssertEqual(try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: -400)).marker, 0)
    }

    /// « < 5 »: the band is open on the low side and runs to the bar's edge.
    func testAOneSidedRangeIsHalfOpen() throws {
        let upper = try XCTUnwrap(LabRangeBar(low: nil, high: 5, value: 2.5))
        XCTAssertTrue(upper.openLow)
        XCTAssertFalse(upper.openHigh)
        XCTAssertEqual(upper.bandStart, 0)
        XCTAssertEqual(upper.bandEnd, 2.0 / 3.0, accuracy: 1e-9)
        XCTAssertLessThan(upper.marker, upper.bandEnd)
        XCTAssertGreaterThan(try XCTUnwrap(LabRangeBar(low: nil, high: 5, value: 6)).marker, upper.bandEnd)

        let lower = try XCTUnwrap(LabRangeBar(low: 40, high: nil, value: 55))
        XCTAssertFalse(lower.openLow)
        XCTAssertTrue(lower.openHigh)
        XCTAssertEqual(lower.bandStart, 1.0 / 3.0, accuracy: 1e-9)
        XCTAssertEqual(lower.bandEnd, 1)
        XCTAssertGreaterThan(lower.marker, lower.bandStart)

        // A limit of zero still has a scale to be drawn on.
        let zero = try XCTUnwrap(LabRangeBar(low: nil, high: 0, value: 0.2))
        XCTAssertGreaterThan(zero.marker, zero.bandEnd)
        XCTAssertNil(LabRangeBar(low: nil, high: nil, value: 1))
    }

    func testOnlyAReleasedNumericResultWithNumericLimitsInItsOwnUnitGetsABar() throws {
        XCTAssertNotNil(LabRangeBar(result: try row(id: "a")))
        XCTAssertNotNil(LabRangeBar(result: try row(id: "b", range: "3.9 - 6.1")), "a unitless range is in the result's unit")
        XCTAssertNotNil(LabRangeBar(result: try row(id: "c", range: "<= 6.1 mmol/L")))

        XCTAssertNil(LabRangeBar(result: try row(id: "d", released: false)), "an unreleased result has nothing to draw")
        XCTAssertNil(LabRangeBar(result: try row(id: "e", status: "PENDING")))
        XCTAssertNil(LabRangeBar(result: try row(id: "f", value: "Négatif", range: "Négatif")), "a word keeps its text range")
        XCTAssertNil(LabRangeBar(result: try row(id: "g", value: "<0.5")))
        XCTAssertNil(LabRangeBar(result: try row(id: "h", range: "Négatif")))
        XCTAssertNil(LabRangeBar(result: try row(id: "i", range: nil)))
        XCTAssertNil(LabRangeBar(result: try row(id: "j", range: "70 - 110 mg/dL")), "limits in another unit are not this value's scale")
        XCTAssertNil(LabRangeBar(result: try row(id: "k", unitMismatch: true)))
    }

    /// The marker's colour is the status the server sent; the bar re-grades nothing.
    func testTheMarkerTakesTheServersStatusEvenWhenTheNumbersDisagree() throws {
        // Inside the limits on the numbers, CRITICAL on the wire: red.
        let critical = try row(id: "a", value: "5.0", status: "CRITICAL")
        XCTAssertNotNil(LabRangeBar(result: critical))
        XCTAssertEqual(critical.tone, .negative)
        // Outside the limits on the numbers, NORMAL on the wire: still not orange.
        let normal = try row(id: "b", value: "9.9", status: "NORMAL")
        XCTAssertEqual(normal.tone, .positive)
        XCTAssertEqual(try row(id: "c", value: "3.0", status: "ABNORMAL_LOW").tone, .attention)
        XCTAssertEqual(try row(id: "d", value: "7.0", status: "ABNORMAL_HIGH").tone, .attention)
    }

    // MARK: - The trend

    func testTheTrendKeepsEarlierReleasedResultsOfTheSameTestAndUnitOldestFirst() throws {
        let opened = try row(id: "now", value: "5.6", resulted: "2026-11-25T09:00:00")
        let visible = [
            opened,
            try row(id: "oct", value: "6.4", status: "ABNORMAL_HIGH", resulted: "2026-10-12T09:00:00"),
            try row(id: "sep", value: "5,1", resulted: "2026-09-03T09:00:00"),
            try row(id: "later", value: "5.0", resulted: "2026-12-01T09:00:00"),
            try row(id: "other-test", code: "HGB", value: "13", unit: "g/dL", resulted: "2026-10-01T09:00:00"),
            try row(id: "other-unit", value: "101", unit: "mg/dL", resulted: "2026-08-01T09:00:00"),
            try row(id: "unreleased", value: nil, status: "PENDING", released: false, resulted: "2026-07-01T09:00:00"),
            try row(id: "censored", value: "<2.0", resulted: "2026-06-01T09:00:00"),
            try row(id: "word", value: "Négatif", resulted: "2026-05-01T09:00:00"),
            try row(id: "no-code", code: nil, value: "5.5", resulted: "2026-04-01T09:00:00"),
        ]
        let points = LabTrend.points(for: opened, in: visible)
        XCTAssertEqual(points.map { $0.id }, ["sep", "oct", "now"])
        XCTAssertEqual(points.map { $0.value }, [5.1, 6.4, 5.6])
        XCTAssertEqual(points.map { $0.dateText }, ["03/09/2026", "12/10/2026", "25/11/2026"])
        XCTAssertEqual(points.map { $0.valueText }, ["5,1 mmol/L", "6.4 mmol/L", "5.6 mmol/L"])
        XCTAssertEqual(points.map { $0.isCurrent }, [false, false, true])
        // « 5,1 » is a number to a reader and a point on the chart, but the
        // server could not have graded it (Double.parseDouble), so it keeps
        // the neutral colour the list gives it: nothing is re-graded here.
        XCTAssertEqual(points.map { $0.tone }, [.neutral, .attention, .positive])
    }

    func testADifferentUnitIsNeverMixedOntoTheChart() throws {
        let opened = try row(id: "now", value: "5.6", unit: "mmol/L")
        let visible = [
            try row(id: "mg", value: "101", unit: "mg/dL", resulted: "2026-10-01T09:00:00"),
            try row(id: "case", value: "5.0", unit: "MMOL/L", resulted: "2026-09-01T09:00:00"),
            try row(id: "none", value: "5.0", unit: nil, resulted: "2026-08-01T09:00:00"),
        ]
        XCTAssertEqual(LabTrend.points(for: opened, in: visible), [], "three other units leave one point: no trend")
        let same = try row(id: "same", value: "5.0", unit: " mmol/L ", resulted: "2026-07-01T09:00:00")
        XCTAssertEqual(LabTrend.points(for: opened, in: visible + [same]).map { $0.id }, ["same", "now"])
        // Two unitless results of one test are in the same (absent) unit.
        let bare = try row(id: "bare", value: "1.2", unit: nil, range: nil)
        let bareBefore = try row(id: "bare-before", value: "1.1", unit: "", range: nil, resulted: "2026-01-01T09:00:00")
        XCTAssertEqual(LabTrend.points(for: bare, in: [bareBefore]).map { $0.id }, ["bare-before", "bare"])
    }

    func testFewerThanTwoPointsIsNotATrend() throws {
        let opened = try row(id: "only")
        XCTAssertEqual(LabTrend.points(for: opened, in: []), [])
        XCTAssertEqual(LabTrend.points(for: opened, in: [opened]), [], "the opened result is not its own history")
        XCTAssertEqual(LabTrend.points(for: opened, in: [opened, opened]), [])
        let earlier = try row(id: "earlier", resulted: "2026-01-01T09:00:00")
        XCTAssertEqual(LabTrend.points(for: opened, in: [earlier]).count, 2)
    }

    func testAResultThatCannotBeAPointHasNoTrend() throws {
        let earlier = [try row(id: "a", resulted: "2026-01-01T09:00:00"), try row(id: "b", resulted: "2026-02-01T09:00:00")]
        XCTAssertEqual(LabTrend.points(for: try row(id: "p", value: nil, status: "PENDING", released: false), in: earlier), [])
        XCTAssertEqual(LabTrend.points(for: try row(id: "q", value: "Négatif"), in: earlier), [])
        XCTAssertEqual(LabTrend.points(for: try row(id: "r", code: " "), in: earlier), [])
        XCTAssertEqual(LabTrend.points(for: try row(id: "s", resulted: nil), in: earlier), [])
    }

    func testOnlyTheLastTenPointsAreKept() throws {
        let opened = try row(id: "m13", value: "13", resulted: "2027-01-15T09:00:00")
        let earlier = try (1 ... 12).map { month in
            try row(id: String(format: "m%02d", month), value: String(month),
                    resulted: String(format: "2026-%02d-15T09:00:00", month))
        }
        let points = LabTrend.points(for: opened, in: earlier.shuffled())
        XCTAssertEqual(points.count, LabTrend.maxPoints)
        XCTAssertEqual(points.first?.id, "m04")
        XCTAssertEqual(points.last?.id, "m13")
        XCTAssertEqual(points.map { $0.value }, (4 ... 13).map { Double($0) })
    }

    /// The day the sample was taken, when the lab recorded one, is the date
    /// the result shows, and so the date of its point.
    func testAPointIsDatedByItsCollectionWhenThereIsOne() throws {
        let opened = try row(id: "now", collected: "2026-11-24T07:30:00", resulted: "2026-11-25T09:00:00")
        let earlier = try row(id: "before", collected: "2026-11-01T07:30:00", resulted: "2026-11-30T09:00:00")
        let points = LabTrend.points(for: opened, in: [earlier])
        XCTAssertEqual(points.map { $0.dateText }, ["01/11/2026", "24/11/2026"])
    }

    // MARK: - Reading every page the patient can see

    @MainActor
    func testTheTrendReadsEveryPageOfTheExistingListAndNoOtherEndpoint() async throws {
        StubURLProtocol.reset()
        // 45 results of one test, newest first, twenty to a page (asked 21 at a time).
        let all: [[String: Any]] = (0 ..< 45).map { index in
            ["id": "r\(index)", "testCode": "GLU", "value": String(100 - index), "unit": "mg/dL",
             "status": "NORMAL", "released": true,
             "resultedAt": String(format: "2026-%02d-%02dT09:00:00", 12 - index / 28, 28 - index % 28)]
        }
        StubURLProtocol.responder = { request in
            guard let url = request.url, url.path.hasSuffix("/me/patient/lab-results"),
                  let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems,
                  let offset = items.first(where: { $0.name == "offset" })?.value.flatMap(Int.init),
                  let limit = items.first(where: { $0.name == "limit" })?.value.flatMap(Int.init)
            else { return (404, Data()) }
            let page = Array(all.dropFirst(offset).prefix(limit))
            return (200, StubURLProtocol.json(["success": true, "data": page]))
        }
        let opened = try JSONDecoder().decode(LabResultDTO.self, from: JSONSerialization.data(withJSONObject: all[0]))
        let trend = LabTrendViewModel(client: StubURLProtocol.client())
        await trend.load(for: opened)

        XCTAssertEqual(StubURLProtocol.sent.map { $0.url.query ?? "" },
                       ["offset=0&limit=21", "offset=20&limit=21", "offset=40&limit=21"])
        XCTAssertTrue(StubURLProtocol.sent.allSatisfy { $0.path.hasSuffix("/me/patient/lab-results") })
        XCTAssertEqual(trend.points.count, LabTrend.maxPoints)
        XCTAssertEqual(trend.points.last?.id, "r0")
        XCTAssertEqual(trend.points.map { $0.id }, (0 ..< 10).reversed().map { "r\($0)" })
        XCTAssertFalse(trend.failed)
    }

    @MainActor
    func testAServerThatIgnoresTheOffsetDoesNotLoopOrDuplicate() async throws {
        StubURLProtocol.reset()
        let page: [[String: Any]] = (0 ..< 21).map { index in
            ["id": "r\(index)", "testCode": "GLU", "value": "5", "unit": "mmol/L", "status": "NORMAL", "released": true,
             "resultedAt": String(format: "2026-11-%02dT09:00:00", 28 - index)]
        }
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json(["success": true, "data": page])) }
        let rows = try await LabTrendViewModel.everyVisibleResult(client: StubURLProtocol.client())
        XCTAssertEqual(rows.count, 20)
        XCTAssertEqual(StubURLProtocol.sent.count, 2)
    }

    @MainActor
    func testNoRequestIsMadeForAResultThatCannotHaveATrendAndAFailureIsNotATrend() async throws {
        StubURLProtocol.reset()
        StubURLProtocol.responder = { _ in (500, Data()) }
        let trend = LabTrendViewModel(client: StubURLProtocol.client())
        await trend.load(for: try row(id: "word", value: "Négatif"))
        await trend.load(for: try row(id: "pending", value: nil, status: "PENDING", released: false))
        XCTAssertTrue(StubURLProtocol.sent.isEmpty)
        XCTAssertFalse(trend.failed)

        await trend.load(for: try row(id: "numeric"))
        XCTAssertTrue(trend.failed)
        XCTAssertTrue(trend.points.isEmpty)
    }
}
