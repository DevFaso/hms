import SwiftUI
import UniformTypeIdentifiers

struct ApprovedRecordCopy: FileDocument {
    static var readableContentTypes: [UTType] { [.pdf] }
    let bytes: Data

    init(bytes: Data) { self.bytes = bytes }
    init(configuration: ReadConfiguration) throws {
        guard let bytes = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        self.bytes = bytes
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: bytes)
    }

    static func download(id: String, client: APIClient = .shared) async throws -> ApprovedRecordCopy {
        guard let requestId = UUID(uuidString: id) else { throw URLError(.badURL) }
        let (bytes, type) = try await client.downloadFile("/me/patient/roi-requests/\(requestId.uuidString.lowercased())/record.pdf")
        guard type == "application/pdf", bytes.starts(with: Data("%PDF-".utf8)) else { throw CocoaError(.fileReadCorruptFile) }
        return ApprovedRecordCopy(bytes: bytes)
    }
}

struct ApprovedRecordCopyButton: View {
    let id: String
    @State private var copy: ApprovedRecordCopy?
    @State private var loading = false
    @State private var exporting = false
    @State private var failed = false

    var body: some View {
        Button("rr_export".localized) {
            loading = true
            failed = false
        }
        .disabled(loading || exporting)
        .task(id: loading) {
            guard loading else { return }
            defer { loading = false }
            do {
                let document = try await ApprovedRecordCopy.download(id: id)
                try Task.checkCancellation()
                copy = document
                exporting = true
            } catch { if !Task.isCancelled { failed = true } }
        }
        .onChange(of: exporting) { _, presented in if !presented { copy = nil } }
        .fileExporter(isPresented: $exporting, document: copy, contentType: .pdf, defaultFilename: "rr_export_filename".localized) { result in
            copy = nil
            if case .failure(let error) = result { failed = (error as NSError).code != NSUserCancelledError }
        }
        if failed { Text("rr_export_failed".localized) }
    }
}
