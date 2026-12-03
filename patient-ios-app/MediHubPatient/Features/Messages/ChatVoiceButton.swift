import AVFoundation
import SwiftUI

@MainActor
private final class VoiceCapture: NSObject, AVAudioRecorderDelegate, ObservableObject {
    private var recorder: AVAudioRecorder?
    private var file: URL?
    private var generation = UUID()
    var finished: ((Data, Int) -> Void)?
    var failed: (() -> Void)?

    func start() async {
        let attempt = UUID()
        generation = attempt
        let granted = await AVAudioApplication.requestRecordPermission()
        guard attempt == generation else { return }
        guard granted else { failed?(); return }
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playAndRecord, mode: .default, options: .defaultToSpeaker)
            try session.setActive(true)
            let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".m4a")
            file = url
            let mic = try AVAudioRecorder(url: url, settings: [
                AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 22050,
                AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 32000
            ])
            recorder = mic
            mic.delegate = self
            guard mic.record(forDuration: 90) else { discard(); failed?(); return }
        } catch { discard(); failed?() }
    }

    func stop() {
        guard let recorder else { discard(); failed?(); return }
        recorder.stop()
    }

    nonisolated func audioRecorderDidFinishRecording(_ recorder: AVAudioRecorder, successfully flag: Bool) {
        Task { @MainActor in
            guard self.recorder === recorder else { return }
            do {
                guard flag, let url = file else { throw CocoaError(.fileReadUnknown) }
                let handle = try FileHandle(forReadingFrom: url)
                defer { try? handle.close() }
                guard let bytes = try handle.read(upToCount: 5 * 1024 * 1024 + 1),
                      !bytes.isEmpty, bytes.count <= 5 * 1024 * 1024 else { throw CocoaError(.fileReadTooLarge) }
                let audio = try AVAudioFile(forReading: url)
                let seconds = min(90, max(1, Int(ceil(Double(audio.length) / audio.processingFormat.sampleRate))))
                discard()
                finished?(bytes, seconds)
            } catch { discard(); failed?() }
        }
    }

    func discard() {
        generation = UUID()
        let hadSession = file != nil || recorder != nil
        recorder?.delegate = nil
        recorder?.stop()
        recorder = nil
        if let file { try? FileManager.default.removeItem(at: file) }
        file = nil
        if hadSession { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
    }
}

struct ChatVoiceButton: View {
    @Binding var recording: Bool
    let enabled: Bool
    let onMemo: (Data, Int) -> Void
    let onFailure: () -> Void
    @StateObject private var capture = VoiceCapture()
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        Button((recording ? "chat_stop_memo" : "chat_record_memo").localized) {
            if recording { capture.stop(); return }
            recording = true
            capture.finished = { data, seconds in recording = false; onMemo(data, seconds) }
            capture.failed = { recording = false; onFailure() }
            Task { await capture.start() }
        }
        .disabled(!enabled && !recording)
        .onChange(of: scenePhase) { _, phase in
            if phase == .background { capture.discard(); recording = false }
        }
        .onDisappear { capture.discard(); recording = false }
    }
}
