import SwiftUI
import PDFKit

struct PatientImagingStudy: Decodable, Identifiable {
    let imagingOrderId: String
    var id: String { imagingOrderId }
    let studyType: String?
    let modality: String?
    let bodyRegion: String?
    let laterality: String?
    let orderedAt: String?
    let hospitalName: String?
    let reports: [ReleasedImagingReport]
    let images: [ReleasedImagingImage]
}

struct ReleasedImagingReport: Decodable, Identifiable {
    let id: String
    let reportStatus: String
    let reportVersion: Int?
    let reportTitle: String?
    let technique: String?
    let findings: String?
    let impression: String?
    let recommendations: String?
    let comparisonStudies: String?
    let signedByName: String?
    let signedAt: String?

    var statusLabel: String {
        switch reportStatus {
        case "FINAL", "SIGNED": return "imaging_final".localized
        case "CORRECTED": return "imaging_corrected".localized
        case "AMENDED", "ADDENDUM": return "imaging_amended".localized
        case "PRELIMINARY": return "imaging_preliminary".localized
        default: return reportStatus
        }
    }
}

struct ReleasedImagingImage: Decodable, Identifiable {
    let id: String
    let contentType: String
    let caption: String?
}

struct PatientImagingService {
    var client: APIClient = .shared
    var proxyPatientId: UUID? = nil
    private var base: String {
        guard let proxyPatientId else { return "/me/patient/imaging" }
        return "/me/patient/proxy-access/" + proxyPatientId.uuidString.lowercased() + "/imaging"
    }
    func studies() async throws -> [PatientImagingStudy] {
        try await client.get(base)
    }
    func image(id: String) async throws -> (Data, String) {
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "-"))
        guard !id.isEmpty, id.unicodeScalars.allSatisfy(allowed.contains) else { throw APIError.unknown }
        let (data, mime) = try await client.downloadFile(base + "/images/\(id)/content")
        guard let mime, ["image/png", "image/webp", "image/jpeg", "application/pdf"].contains(mime) else { throw APIError.unknown }
        return (data, mime)
    }
}

struct PatientImagingView: View {
    private let service: PatientImagingService
    init(proxyPatientId: UUID? = nil) {
        service = PatientImagingService(proxyPatientId: proxyPatientId)
    }
    @State private var studies: [PatientImagingStudy]?
    @State private var failed = false
    @State private var attempt = 0
    @State private var loadID = UUID()
    @State private var selected: ReleasedImagingImage?

    var body: some View {
        List {
            if failed {
                Text("imaging_failed".localized)
                Button("retry".localized) { attempt += 1 }
            } else if let studies {
                if studies.isEmpty { Text("imaging_empty".localized) }
                ForEach(studies) { study in
                    Section(study.studyType ?? "imaging_title".localized) {
                        Text([imagingCode(study.modality), study.bodyRegion, imagingCode(study.laterality),
                              study.hospitalName, study.orderedAt.flatMap(RecordDateTime.display)].compactMap { $0 }.joined(separator: " / "))
                        ForEach(study.reports) { report in
                            VStack(alignment: .leading, spacing: 6) {
                                Text([report.reportTitle, report.reportVersion.map { "v\($0)" }, report.statusLabel]
                                    .compactMap { $0 }.joined(separator: " / ")).font(.headline)
                                field("imaging_technique", report.technique)
                                field("imaging_findings", report.findings)
                                field("imaging_impression", report.impression)
                                field("imaging_recommendations", report.recommendations)
                                field("imaging_comparison", report.comparisonStudies)
                                field("imaging_signed", report.signedByName)
                                if let date = report.signedAt.flatMap(RecordDateTime.display) { Text(date).font(.caption) }
                            }
                        }
                        ForEach(study.images) { image in
                            Button(image.caption ?? "imaging_open".localized) { selected = image }
                        }
                    }
                }
            } else { ProgressView() }
        }
        .navigationTitle("imaging_title".localized)
        .refreshable { await load() }
        .task(id: attempt) { await load() }
        .sheet(item: $selected) { image in ImagingViewer(image: image, service: service) {
            if service.proxyPatientId != nil {
                loadID = UUID()
                selected = nil
                studies = nil
                failed = true
            }
        } }
    }

    @ViewBuilder private func field(_ key: String, _ text: String?) -> some View {
        if let text, !text.isEmpty { Text(key.localized).font(.caption.bold()); Text(text) }
    }

    private func load() async {
        let id = UUID()
        loadID = id
        selected = nil
        studies = nil
        failed = false
        do {
            let fresh = try await service.studies()
            if loadID == id && !Task.isCancelled { studies = fresh }
        } catch { if loadID == id && !Task.isCancelled { failed = true } }
    }
}

private struct ImagingViewer: View {
    let image: ReleasedImagingImage
    let service: PatientImagingService
    let onFailure: () -> Void
    @Environment(\.dismiss) var dismiss
    @State private var pdf: PDFDocument?
    @State private var raster: UIImage?
    @State private var failed = false
    @State private var attempt = 0

    var body: some View {
        NavigationStack {
            Group {
                if let pdf { ImagingPDF(document: pdf) }
                else if let raster { Image(uiImage: raster).resizable().scaledToFit().accessibilityLabel(image.caption ?? "imaging_open".localized) }
                else if failed { VStack { Text("imaging_failed".localized); Button("retry".localized) { attempt += 1 } } }
                else { ProgressView() }
            }
            .navigationTitle(image.caption ?? "imaging_open".localized)
            .toolbar { Button("close".localized) { dismiss() } }
        }
        .task(id: attempt) {
            pdf = nil; raster = nil; failed = false
            do {
                let (data, type) = try await service.image(id: image.id)
                try Task.checkCancellation()
                if type == "application/pdf" { pdf = PDFDocument(data: data) } else { raster = UIImage(data: data) }
                failed = pdf == nil && raster == nil
            } catch { if !Task.isCancelled { failed = true; onFailure() } }
        }
    }
}

private struct ImagingPDF: UIViewRepresentable {
    let document: PDFDocument
    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.autoScales = true
        view.document = document
        return view
    }
    func updateUIView(_ view: PDFView, context: Context) {
        if view.document !== document { view.document = document }
    }
}

private func imagingCode(_ code: String?) -> String? {
    guard let code else { return nil }
    let key = "imaging_code_" + code.lowercased()
    let label = key.localized
    return label == key ? nil : label
}
