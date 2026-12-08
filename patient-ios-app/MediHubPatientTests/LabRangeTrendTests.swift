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
        unitMismatch: Bool? = nil,
        gradeUnknown: Bool? = nil,
        corrected: Bool? = nil
    ) throws -> LabResultDTO {
        var json: [String: Any] = ["id": id, "status": status, "released": released]
        json["testCode"] = code
        json["value"] = value
        json["unit"] = unit
        json["referenceRange"] = range
        json["collectedAt"] = collected
        json["resultedAt"] = resulted
        json["unitMismatch"] = unitMismatch
        json["gradeUnknown"] = gradeUnknown
        json["corrected"] = corrected
        return try JSONDecoder().decode(LabResultDTO.self, from: JSONSerialization.data(withJSONObject: json))
    }

    // MARK: - A plain number

    func testOnlyAPlainNumberIsANumber() {
        XCTAssertEqual(LabNumber.parse("7.9"), 7.9)
        XCTAssertEqual(LabNumber.parse(" 7,9 "), 7.9)
        XCTAssertEqual(LabNumber.parse("-0.5"), -0.5)
        XCTAssertEqual(LabNumber.parse("140"), 140)
        XCTAssertEqual(LabNumber.parse("+2"), 2)
        for text in ["<0.5", "> 1", "1/64", "1 200", ">1", "1:160", "Négatif", "Positive", "7.9 mmol/L", "1 000", "", "  ", ".5", "5.", "1e3", "NaN"] {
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
        for text in ["Négatif", "Negative", "Non réactif", "", "  ", "6.1 - 3.9", "5 - 5", "3.9-6.1", "3.9 -", "abc - def", "see report"] {
            XCTAssertNil(LabReferenceBounds.parse(text), text)
        }
        XCTAssertNil(LabReferenceBounds.parse(nil))
    }

    // MARK: - The bar

    /// Three equal thirds: one range-width below, the range, one above.
    func testATwoSidedRangeIsTheMiddleThirdOfTheTrack() throws {
        let bar = try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: 5))
        XCTAssertEqual(bar.bandStart, 1.0 / 3.0, accuracy: 1e-9)
        XCTAssertEqual(bar.bandEnd, 2.0 / 3.0, accuracy: 1e-9)
        XCTAssertEqual(bar.marker, 0.5, accuracy: 1e-9)
        XCTAssertFalse(bar.clipped)
        XCTAssertFalse(bar.openLow)
        XCTAssertFalse(bar.openHigh)
        XCTAssertEqual(try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: 4)).marker, 1.0 / 3.0, accuracy: 1e-9)
        XCTAssertEqual(try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: 6)).marker, 2.0 / 3.0, accuracy: 1e-9)
        XCTAssertEqual(try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: 3)).marker, 1.0 / 6.0, accuracy: 1e-9)
        XCTAssertEqual(try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: 8)).marker, 1, accuracy: 1e-9)
        XCTAssertFalse(try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: 8)).clipped, "the edge itself is on the scale")
        XCTAssertNil(LabRangeBar(low: 5, high: 5, value: 5))
    }

    func testAValueBeyondTheTrackIsPinnedToTheEdgeAndSaidToBe() throws {
        let far = try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: 400))
        XCTAssertEqual(far.marker, 1)
        XCTAssertTrue(far.clipped)
        let below = try XCTUnwrap(LabRangeBar(low: 4, high: 6, value: -400))
        XCTAssertEqual(below.marker, 0)
        XCTAssertTrue(below.clipped)
    }

    /// « <= 5 »: the limit is the centre, half the track is the size of the
    /// limit, and the in-range half is shaded and open at its outer end.
    func testAOneSidedRangeIsHalfOpen() throws {
        let upper = try XCTUnwrap(LabRangeBar(low: nil, high: 5, value: 2.5))
        XCTAssertTrue(upper.openLow)
        XCTAssertFalse(upper.openHigh)
        XCTAssertEqual(upper.bandStart, 0)
        XCTAssertEqual(upper.bandEnd, 0.5)
        XCTAssertEqual(upper.marker, 0.25, accuracy: 1e-9)
        XCTAssertEqual(try XCTUnwrap(LabRangeBar(low: nil, high: 5, value: 5)).marker, 0.5, accuracy: 1e-9)
        XCTAssertEqual(try XCTUnwrap(LabRangeBar(low: nil, high: 5, value: 6)).marker, 0.6, accuracy: 1e-9)
        XCTAssertTrue(try XCTUnwrap(LabRangeBar(low: nil, high: 5, value: 11)).clipped)

        let lower = try XCTUnwrap(LabRangeBar(low: 40, high: nil, value: 60))
        XCTAssertFalse(lower.openLow)
        XCTAssertTrue(lower.openHigh)
        XCTAssertEqual(lower.bandStart, 0.5)
        XCTAssertEqual(lower.bandEnd, 1)
        XCTAssertEqual(lower.marker, 0.75, accuracy: 1e-9)

        // A limit of zero still has a scale: half the track spans 1.
        let zero = try XCTUnwrap(LabRangeBar(low: nil, high: 0, value: 0.2))
        XCTAssertEqual(zero.marker, 0.6, accuracy: 1e-9)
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
        XCTAssertNil(LabRangeBar(result: try row(id: "l", gradeUnknown: true)))
        // The two units are compared only when both are stated, case ignored.
        XCTAssertNotNil(LabRangeBar(result: try row(id: "m", range: "3.9 - 6.1 MMOL/L")))
        XCTAssertNotNil(LabRangeBar(result: try row(id: "n", unit: nil)), "a result with no unit is accepted")
        XCTAssertNotNil(LabRangeBar(result: try row(id: "o", value: "5,2")))
    }

    /// The marker's colour is the status the server sent; the bar re-grades nothing.
    func testTheMarkerTakesTheServersStatusEvenWhenTheNumbersDisagree() throws {
        // Inside the limits on the numbers, CRITICAL on the wire: red.
        let critical = try row(id: "a", value: "5.0", status: "CRITICAL")
        XCTAssertNotNil(LabRangeBar(result: critical))
        XCTAssertEqual(LabFlagTone(result: critical), .critical)
        // Outside the limits on the numbers, NORMAL on the wire: still green.
        XCTAssertEqual(LabFlagTone(result: try row(id: "b", value: "9.9", status: "NORMAL")), .normal)
        XCTAssertEqual(LabFlagTone(result: try row(id: "c", value: "3.0", status: "ABNORMAL_LOW")), .low)
        XCTAssertEqual(LabFlagTone(result: try row(id: "d", value: "7.0", status: "ABNORMAL_HIGH")), .high)
        XCTAssertEqual(LabFlagTone(result: try row(id: "e", status: "ABNORMAL")), .abnormal)
    }

    /// LOW and HIGH read as ABNORMAL_LOW and ABNORMAL_HIGH do.
    func testLowIsBlueAndHighIsAmberUnderEitherName() throws {
        XCTAssertEqual(LabFlagTone(status: "LOW"), .low)
        XCTAssertEqual(LabFlagTone(status: "ABNORMAL_LOW"), .low)
        XCTAssertEqual(LabFlagTone(status: " high "), .high)
        XCTAssertEqual(LabFlagTone(status: "ABNORMAL_HIGH"), .high)
        XCTAssertEqual(LabFlagTone(result: try row(id: "a", value: "3.0", status: "LOW")), .low)
        XCTAssertEqual(LabFlagTone(result: try row(id: "b", value: "7.0", status: "HIGH")), .high)
        XCTAssertEqual(LabFlagTone.low.color, LabFlagTone(status: "LOW").color)
        XCTAssertNotEqual(LabFlagTone.low, LabFlagTone.high)
    }

    /// Equal values with no band would give the chart an axis of no height.
    func testEqualValuesWithoutABandGetAnAxisCentredOnTheValue() {
        let flat = LabTrend.axis(values: [5, 5, 5], band: nil)
        XCTAssertEqual(flat.lowerBound, 4.5, accuracy: 1e-9)
        XCTAssertEqual(flat.upperBound, 5.5, accuracy: 1e-9)
        let negative = LabTrend.axis(values: [-20, -20], band: nil)
        XCTAssertEqual(negative.lowerBound, -22, accuracy: 1e-9)
        XCTAssertEqual(negative.upperBound, -18, accuracy: 1e-9)
        let zero = LabTrend.axis(values: [0, 0], band: nil)
        XCTAssertEqual(zero.lowerBound, -1, accuracy: 1e-9)
        XCTAssertEqual(zero.upperBound, 1, accuracy: 1e-9)
        // With a band, or with values that differ, the axis holds them all.
        let banded = LabTrend.axis(values: [5, 5], band: LabReferenceBounds(low: 4, high: 6, unit: nil))
        XCTAssertLessThan(banded.lowerBound, 4)
        XCTAssertGreaterThan(banded.upperBound, 6)
        let spread = LabTrend.axis(values: [4, 8], band: nil)
        XCTAssertLessThan(spread.lowerBound, 4)
        XCTAssertGreaterThan(spread.upperBound, 8)
    }

    /// Anything that is not a grade, and a result nothing graded, is grey.
    func testAnUngradedResultIsNeutral() throws {
        XCTAssertEqual(LabFlagTone(result: try row(id: "a", status: "UNKNOWN")), LabFlagTone.none)
        XCTAssertEqual(LabFlagTone(result: try row(id: "b", status: "QUALITATIVE")), LabFlagTone.none)
        XCTAssertEqual(LabFlagTone(result: try row(id: "c", unitMismatch: true)), LabFlagTone.none)
        XCTAssertEqual(LabFlagTone(result: try row(id: "d", gradeUnknown: true)), LabFlagTone.none)
        XCTAssertEqual(LabFlagTone(result: try row(id: "e", status: "PENDING", released: false)), LabFlagTone.none)
        // A flag the server did send is kept even when it compared nothing.
        XCTAssertEqual(LabFlagTone(result: try row(id: "f", status: "CRITICAL", gradeUnknown: true)), .critical)
        XCTAssertEqual(LabFlagTone(result: try row(id: "g", status: "ABNORMAL_HIGH", unitMismatch: true)), .high)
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
        // Each point takes the tone of its own status.
        XCTAssertEqual(points.map { $0.tone }, [.normal, .high, .normal])
        XCTAssertEqual(points.map { $0.dateTimeText }, ["03/09/2026 09:00", "12/10/2026 09:00", "25/11/2026 09:00"])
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

    /// The opened result closes the trend even when another shares its
    /// instant, and the band is the opened result's own comparable range.
    func testTheOpenedResultIsLastAndGivesTheBand() throws {
        let opened = try row(id: "a-opened", value: "5.6", corrected: true)
        let twin = try row(id: "z-twin", value: "5.5")
        let before = try row(id: "m", value: "5.0", range: "70 - 110 mg/dL", resulted: "2026-10-01T09:00:00")
        let points = LabTrend.points(for: opened, in: [twin, before, opened])
        XCTAssertEqual(points.map { $0.id }, ["m", "z-twin", "a-opened"])
        XCTAssertEqual(points.map { $0.corrected }, [false, false, true])
        XCTAssertEqual(LabTrend.band(for: opened), LabReferenceBounds(low: 3.9, high: 6.1, unit: "mmol/L"))
        XCTAssertNil(LabTrend.band(for: try row(id: "q", range: "Négatif")))
        XCTAssertNil(LabTrend.band(for: try row(id: "r", gradeUnknown: true)))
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
        var all: [[String: Any]] = []
        for index in 0 ..< 45 {
            let month: Int = 12 - index / 28
            let day: Int = 28 - index % 28
            let stamp: String = String(format: "2026-%02d-%02dT09:00:00", month, day)
            var item: [String: Any] = ["testCode": "GLU", "unit": "mg/dL", "status": "NORMAL", "released": true]
            item["id"] = "r\(index)"
            item["value"] = String(100 - index)
            item["resultedAt"] = stamp
            all.append(item)
        }
        let served = all
        StubURLProtocol.responder = { request in
            guard let url = request.url, url.path.hasSuffix("/me/patient/lab-results"),
                  let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems,
                  let offset = items.first(where: { $0.name == "offset" })?.value.flatMap(Int.init),
                  let limit = items.first(where: { $0.name == "limit" })?.value.flatMap(Int.init)
            else { return (404, Data()) }
            let page = Array(served.dropFirst(offset).prefix(limit))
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
        var page: [[String: Any]] = []
        for index in 0 ..< 21 {
            let stamp: String = String(format: "2026-11-%02dT09:00:00", 28 - index)
            var item: [String: Any] = ["testCode": "GLU", "value": "5", "unit": "mmol/L", "status": "NORMAL", "released": true]
            item["id"] = "r\(index)"
            item["resultedAt"] = stamp
            page.append(item)
        }
        let served = page
        StubURLProtocol.responder = { _ in (200, StubURLProtocol.json(["success": true, "data": served])) }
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
