import Charts
import SwiftUI

extension LabFlagTone {
    /// Green, blue, amber, amber, red, grey: the web portal's colours for
    /// the same flags.
    var color: Color {
        switch self {
        case .normal: .green
        case .low: .blue
        case .high, .abnormal: .orange
        case .critical: .red
        case .none: .gray
        }
    }
}

/// A limit as it is printed under the track: « 3.9 », « 40 ».
enum LabLimitText {
    static func text(_ limit: Double) -> String {
        limit == limit.rounded() && abs(limit) < 1e15 ? String(Int64(limit)) : String(limit)
    }
}

// MARK: - Reference-range bar

/// The reference range as a bar, with a marker at the value.
///
/// The marker takes the colour of the status the server sent for the result;
/// the bar itself decides nothing. The limits are printed under the track,
/// and a note says so when the value is beyond the scale shown. VoiceOver
/// reads one sentence with the value, the range and the status instead of
/// the shapes.
struct LabRangeBarView: View {
    let bar: LabRangeBar
    let tone: LabFlagTone
    /// « Valeur 7,9 mmol/L. Valeurs de référence : 3.5 - 5.1 mmol/L. Normal. »
    let spokenSummary: String

    private static let markerSize: CGFloat = 16
    private static let trackHeight: CGFloat = 8

    /// A half-open range fades out at its open end.
    private var bandFill: LinearGradient {
        let solid = Color.green.opacity(0.45)
        let faded = Color.green.opacity(0.08)
        let colors: [Color] = bar.openLow ? [faded, solid] : (bar.openHigh ? [solid, faded] : [solid, solid])
        return LinearGradient(colors: colors, startPoint: .leading, endPoint: .trailing)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            GeometryReader { geometry in
                let width = geometry.size.width
                let bandWidth = max(CGFloat(bar.bandEnd - bar.bandStart) * width, 2)
                let markerOffset = min(max(CGFloat(bar.marker) * width - Self.markerSize / 2, 0),
                                       max(width - Self.markerSize, 0))
                ZStack(alignment: .leading) {
                    Capsule()
                        .fill(Color(.systemGray5))
                        .frame(height: Self.trackHeight)
                    Rectangle()
                        .fill(bandFill)
                        .frame(width: bandWidth, height: Self.trackHeight)
                        .offset(x: CGFloat(bar.bandStart) * width)
                    Circle()
                        .fill(tone.color)
                        .overlay(Circle().stroke(Color(.systemBackground), lineWidth: 2))
                        .frame(width: Self.markerSize, height: Self.markerSize)
                        .offset(x: markerOffset)
                }
                .frame(width: width, height: Self.markerSize, alignment: .leading)
            }
            .frame(height: Self.markerSize)

            // The limits, under the edges of the shaded part they bound.
            GeometryReader { geometry in
                let width = geometry.size.width
                ZStack {
                    if let low = bar.low {
                        Text(LabLimitText.text(low))
                            .position(x: CGFloat(bar.bandStart) * width, y: geometry.size.height / 2)
                    }
                    if let high = bar.high {
                        Text(LabLimitText.text(high))
                            .position(x: CGFloat(bar.bandEnd) * width, y: geometry.size.height / 2)
                    }
                }
                .font(.caption2)
                .foregroundColor(.secondary)
            }
            .frame(height: 14)

            if bar.clipped {
                Text("lab_range_outside_scale".localized)
                    .font(.caption)
                    .foregroundColor(.secondary)
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(bar.clipped
            ? spokenSummary + " " + "lab_range_outside_scale".localized
            : spokenSummary))
    }
}

// MARK: - Trend

/// The values of the test as evenly spaced points joined by a line, each
/// with its value above it and in the colour of its own status, the opened
/// result's reference values shaded behind them, and the same points again
/// as a list (date and time, value with unit, flag, correction mark): the
/// list is what VoiceOver reads, and what a patient reads when ten labels do
/// not fit on a small chart.
struct LabTrendSection: View {
    let points: [LabTrendPoint]
    /// The opened result's own comparable range, in the unit every point shares.
    let bounds: LabReferenceBounds?

    private var values: [Double] { points.map { $0.value } }

    /// The vertical scale: every value and both limits, with some air.
    private var domain: ClosedRange<Double> {
        let all = values + [bounds?.low, bounds?.high].compactMap { $0 }
        let lowest = all.min() ?? 0
        let highest = all.max() ?? 1
        let pad = highest > lowest ? (highest - lowest) * 0.15 : max(abs(highest) * 0.15, 1)
        return (lowest - pad) ... (highest + pad)
    }

    /// The shaded band; a half-open range runs to the edge of the plot.
    private var band: ClosedRange<Double>? {
        guard let bounds, bounds.low != nil || bounds.high != nil else { return nil }
        return (bounds.low ?? domain.lowerBound) ... (bounds.high ?? domain.upperBound)
    }

    private var lastIndex: Double { Double(max(points.count - 1, 0)) }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("lab_trend_caption".localized)
                .font(.caption)
                .foregroundColor(.secondary)

            Chart {
                if let band {
                    RectangleMark(
                        xStart: .value("order", -0.5),
                        xEnd: .value("order", lastIndex + 0.5),
                        yStart: .value("value", band.lowerBound),
                        yEnd: .value("value", band.upperBound)
                    )
                    .foregroundStyle(Color.green.opacity(0.14))
                }
                ForEach(Array(points.enumerated()), id: \.element.id) { index, point in
                    LineMark(x: .value("order", Double(index)), y: .value("value", point.value))
                        .foregroundStyle(Color.secondary)
                }
                ForEach(Array(points.enumerated()), id: \.element.id) { index, point in
                    PointMark(x: .value("order", Double(index)), y: .value("value", point.value))
                        .foregroundStyle(point.tone.color)
                        .symbolSize(point.isCurrent ? 120 : 60)
                        .annotation(position: .top, spacing: 2) {
                            Text(point.numberText).font(.caption2)
                        }
                }
            }
            .chartXScale(domain: -0.5 ... (lastIndex + 0.5))
            .chartYScale(domain: domain)
            .chartXAxis(.hidden)
            .frame(height: 180)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text("lab_trend_chart_label".localized))

            // Ten dd/MM/yyyy labels do not fit under ten points on a phone:
            // the first and the last date sit under the plot, and every
            // point's date is in the list below.
            if let first = points.first, let last = points.last {
                HStack {
                    Text(first.dateText)
                    Spacer()
                    Text(last.dateText)
                }
                .font(.caption2)
                .foregroundColor(.secondary)
                .accessibilityHidden(true)
            }
            if band != nil {
                Text("lab_trend_band_note".localized)
                    .font(.caption)
                    .foregroundColor(.secondary)
            }

            Text("lab_trend_values".localized)
                .font(.subheadline.weight(.semibold))
                .padding(.top, 4)
            ForEach(points) { point in
                VStack(alignment: .leading, spacing: 2) {
                    HStack {
                        Circle()
                            .fill(point.tone.color)
                            .frame(width: 8, height: 8)
                            .accessibilityHidden(true)
                        Text(point.dateTimeText)
                        Spacer()
                        Text(point.valueText).bold()
                    }
                    HStack(spacing: 6) {
                        Text(point.statusText)
                        if point.corrected {
                            Text("visit_document_corrected".localized)
                        }
                    }
                    .font(.caption)
                    .foregroundColor(.secondary)
                    .padding(.leading, 16)
                }
                .font(.subheadline)
                .accessibilityElement(children: .combine)
            }
        }
        .padding(.vertical, 4)
    }
}

// MARK: - Loading the results the trend is drawn from

/// Reads every result the patient can already see, page by page, through the
/// same list endpoint and the same `offset` / `limit + 1` contract as the
/// results screen. There is no trend endpoint and none is needed.
@MainActor
final class LabTrendViewModel: ObservableObject {
    @Published private(set) var points: [LabTrendPoint] = []
    @Published private(set) var isLoading = false
    @Published private(set) var failed = false

    static let pageSize = 20
    /// A stop for a server that never runs out of pages; 1 000 results.
    static let maxPages = 50

    private let client: APIClient

    init(client: APIClient = .shared) { self.client = client }

    /// Whether a trend can exist for this result at all; when it cannot, no
    /// request is made.
    static func canTrend(_ result: LabResultDTO) -> Bool {
        !result.isPending
            && LabNumber.parse(result.value) != nil
            && !(result.testCode ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    func load(for result: LabResultDTO) async {
        guard Self.canTrend(result), !isLoading else { return }
        isLoading = true
        failed = false
        defer { isLoading = false }
        do {
            let visible = try await Self.everyVisibleResult(client: client)
            if Task.isCancelled { return }
            points = LabTrend.points(for: result, in: visible)
        } catch {
            if Task.isCancelled { return }
            points = []
            failed = true
        }
    }

    static func everyVisibleResult(client: APIClient) async throws -> [LabResultDTO] {
        var rows: [LabResultDTO] = []
        var seen: Set<String> = []
        for page in 0 ..< maxPages {
            let batch: [LabResultDTO] = try await client.get(APIEndpoints.labResults, queryItems: [
                URLQueryItem(name: "offset", value: String(page * pageSize)),
                URLQueryItem(name: "limit", value: String(pageSize + 1)),
            ])
            // A row already read is not added twice, and a page that adds
            // nothing ends the reading: a server that ignores `offset`
            // repeats its first page for ever.
            let fresh = batch.prefix(pageSize).filter { row in
                guard let id = row.id else { return true }
                return seen.insert(id).inserted
            }
            rows += fresh
            if batch.count <= pageSize || fresh.isEmpty { break }
            try Task.checkCancellation()
        }
        return rows
    }
}
