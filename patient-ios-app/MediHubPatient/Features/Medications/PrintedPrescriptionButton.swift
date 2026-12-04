import SwiftUI
import UniformTypeIdentifiers

struct PrintedPrescription: FileDocument {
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

    static func download(id: String, client: APIClient = .shared) async throws -> PrintedPrescription {
        guard UUID(uuidString: id) != nil else { throw APIError.invalidURL }
        let (bytes, type) = try await client.downloadFile("/me/patient/prescriptions/\(id)/printed-copy")
        guard type == "application/pdf", bytes.starts(with: "%PDF-".utf8) else { throw CocoaError(.fileReadCorruptFile) }
        return PrintedPrescription(bytes: bytes)
    }
}

struct PrintedPrescriptionButton: View {
    let id: String
    @State private var copy: PrintedPrescription?
    @State private var loading = false
    @State private var exporting = false
    @State private var failed = false

    var body: some View {
        Button("rx_printed_copy".localized) {
            loading = true
            failed = false
            Task {
                defer { loading = false }
                do {
                    copy = try await PrintedPrescription.download(id: id)
                    exporting = true
                } catch { failed = true }
            }
        }
        .disabled(loading || exporting)
        .fileExporter(isPresented: $exporting, document: copy, contentType: .pdf, defaultFilename: "rx_printed_filename".localized) { result in
            copy = nil
            if case .failure(let error) = result { failed = (error as NSError).code != NSUserCancelledError }
        }
        if failed { Text("rx_printed_copy_failed".localized) }
    }
}
