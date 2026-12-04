import SwiftUI
import CoreTransferable
import PhotosUI
import UniformTypeIdentifiers

extension APIClient {
    func chatRows<Row: Decodable & Identifiable>(_ path: String) async throws -> [Row] {
        let size = 50
        var page = 0
        var rows: [Row] = []
        var seen = Set<Row.ID>()
        while true {
            try Task.checkCancellation()
            let batch: [Row] = try await get(path, queryItems: [
                URLQueryItem(name: "page", value: String(page)),
                URLQueryItem(name: "size", value: String(size))
            ])
            rows.append(contentsOf: batch.filter { seen.insert($0.id).inserted })
            if batch.count < size { return rows }
            page += 1
        }
    }
}

struct MessagesView: View {
    @StateObject private var vm = MessagesViewModel()
    @State private var search = ""
    private var matchingConversations: [ChatConversationDTO] {
        let term = search.trimmingCharacters(in: .whitespacesAndNewlines)
        return vm.conversations.filter { conversation in
            term.isEmpty || conversation.conversationUserName?.localizedStandardContains(term) == true ||
                conversation.lastMessageContent?.localizedCaseInsensitiveContains(term) == true
        }
    }
    /// A tapped chat notification names the thread to open.
    @ObservedObject private var push = PushManager.shared
    /// Programmatic so a notification tap can open a thread, and so coming
    /// back from a thread (path emptied) refreshes the unread badges.
    @State private var path: [ChatConversationDTO] = []

    var body: some View {
        NavigationStack(path: $path) {
            Group {
                if vm.isLoading, vm.conversations.isEmpty {
                    ProgressView("loading".localized)
                } else if let error = vm.errorMessage, vm.conversations.isEmpty {
                    ContentUnavailableView("error".localized,
                                           systemImage: "exclamationmark.triangle",
                                           description: Text(error))
                } else if vm.conversations.isEmpty {
                    ContentUnavailableView("no_messages".localized,
                                           systemImage: "message",
                                           description: Text("no_messages_desc".localized))
                } else {
                    List(matchingConversations) { conversation in
                        NavigationLink(value: conversation) {
                            ThreadRowView(conversation: conversation)
                        }
                    }
                    .listStyle(.insetGrouped)
                }
            }
            .navigationDestination(for: ChatConversationDTO.self) { conversation in
                MessageThreadView(conversation: conversation)
            }
            .searchable(text: $search, prompt: Text("search_conversations".localized))
            .navigationTitle("tab_messages".localized)
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    // Restored. I removed this on the false premise that
                    // Android had no composer; it does — a FAB backed by an
                    // appointment-history fallback. Without it a patient with
                    // no existing thread cannot contact anyone.
                    NavigationLink(destination: ComposeMessageView()) {
                        Image(systemName: "square.and.pencil")
                    }
                }
            }
            .refreshable { await vm.load() }
        }
        .task {
            await vm.load()
            openRequestedThread()
            // Asked here, in context, once the inbox is on screen: chat is
            // what the notifications are for. Never at a cold start.
            await PushManager.shared.requestAuthorizationIfNeeded()
        }
        .onChange(of: path) { _, newPath in
            // Back from a thread, which was marked read when it opened.
            if newPath.isEmpty { Task { await vm.load() } }
        }
        .onChange(of: push.messagesRequest) { _, request in
            guard request != nil else { return }
            Task {
                await vm.load()
                openRequestedThread()
            }
        }
    }

    /// Opens the thread a tapped notification points at, when that sender is
    /// in the inbox. Either way the request is consumed.
    private func openRequestedThread() {
        guard let request = push.messagesRequest else { return }
        push.messagesRequest = nil
        if request.openUnread {
            if let unread = vm.conversations.first(where: { ($0.unreadCount ?? 0) > 0 }) {
                path = [unread]
            }
            return
        }
        guard let senderId = request.senderId,
              let conversation = vm.conversations.first(where: { $0.conversationUserId == senderId })
        else { return }
        path = [conversation]
    }
}

struct ThreadRowView: View {
    let conversation: ChatConversationDTO

    /// An attachment-only message has no text to preview.
    private var preview: String {
        if let text = conversation.lastMessageContent?.trimmingCharacters(in: .whitespacesAndNewlines),
           !text.isEmpty {
            return text
        }
        return "chat_attachment_preview".localized
    }

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "person.crop.circle.fill")
                .font(.largeTitle).foregroundColor(.accentColor)
            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Text(conversation.conversationUserName ?? "chat_unknown_sender".localized).font(.headline)
                    Spacer()
                    // The backend's LocalDateTime, shown as a time, "Yesterday",
                    // a weekday or a date — never the raw string.
                    if let when = ChatTimestamp.display(conversation.lastMessageTimestamp) {
                        Text(when).font(.caption2)
                            .foregroundColor(.secondary)
                    }
                }
                HStack {
                    Text(preview).font(.subheadline)
                        .foregroundColor(.secondary).lineLimit(1)
                    Spacer()
                    if let unread = conversation.unreadCount, unread > 0 {
                        Text("\(unread)")
                            .font(.caption2).bold().foregroundColor(.white)
                            .padding(6).background(Color("BrandPrimary")).clipShape(Circle())
                            .accessibilityLabel(Text(String(format: "chat_unread_count_a11y".localized, unread)))
                    }
                }
            }
        }
        .padding(.vertical, 4)
    }
}

@MainActor
final class MessagesViewModel: ObservableObject {
    @Published var conversations: [ChatConversationDTO] = []
    @Published var isLoading = false
    @Published var errorMessage: String?

    private var latestLoad = UUID()

    func load() async {
        let request = UUID()
        latestLoad = request
        isLoading = true
        errorMessage = nil
        defer { if request == latestLoad { isLoading = false } }

        // Resolved from /auth/session/bootstrap when the session has no id
        // yet — an SSO session restored from an older build.
        guard let userId = await AuthManager.shared.ensureUserId() else {
            guard request == latestLoad else { return }
            conversations = []
            errorMessage = "error_not_signed_in".localized
            return
        }
        do {
            let result: [ChatConversationDTO] = try await APIClient.shared.chatRows(
                APIEndpoints.chatConversations(userId: userId)
            )
            guard request == latestLoad else { return }
            conversations = result
        } catch {
            // Surfaced rather than swallowed: the previous `try?` turned a
            // 404 into an empty inbox, which is how the broken endpoint went
            // unnoticed. Leaving the screen mid-load is not a failure.
            guard !Self.isCancellation(error) else { return }
            guard request == latestLoad else { return }
            conversations = []
            errorMessage = error.localizedDescription
        }
    }

    static func isCancellation(_ error: Error) -> Bool {
        if error is CancellationError { return true }
        if let url = error as? URLError, url.code == .cancelled { return true }
        return false
    }
}

// MARK: - Message Thread

private enum ChatPhotoError: LocalizedError {
    case invalid
    var errorDescription: String? { "chat_attachment_failed".localized }
}

private struct ChatPhoto: Transferable {
    static let maxBytes = 10 * 1024 * 1024
    let bytes: Data

    static func imageKind(_ data: Data) -> (ext: String, mimeType: String)? {
        if data.count >= 12, data.prefix(4) == Data("RIFF".utf8), data[8..<12] == Data("WEBP".utf8) {
            return ("webp", "image/webp")
        }
        return DocumentUploadRules.imageKind(of: data)
    }

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { received in
            let handle = try FileHandle(forReadingFrom: received.file)
            defer { try? handle.close() }
            guard let bytes = try handle.read(upToCount: maxBytes + 1), bytes.count <= maxBytes else {
                throw ChatPhotoError.invalid
            }
            return ChatPhoto(bytes: bytes)
        }
    }
}

struct MessageThreadView: View {
    @State private var recording = false
    @State private var selectedPhoto: PhotosPickerItem?
    let conversation: ChatConversationDTO
    @StateObject private var vm: MessageThreadViewModel

    init(conversation: ChatConversationDTO, initialDraft: String = "") {
        self.conversation = conversation
        _vm = StateObject(wrappedValue: MessageThreadViewModel(
            otherUserId: conversation.conversationUserId, initialDraft: initialDraft
        ))
    }

    var body: some View {
        VStack(spacing: 0) {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(spacing: 8) {
                        ForEach(vm.messages) { msg in
                            MessageBubble(message: msg, isOwn: msg.senderId == vm.currentUserId)
                                .id(msg.id)
                        }
                    }
                    .padding()
                }
                .refreshable { await vm.load() }
                .onChange(of: vm.messages.count) { _, _ in
                    if let last = vm.messages.last { proxy.scrollTo(last.id, anchor: .bottom) }
                }
            }

            if let error = vm.errorMessage {
                // Published but never rendered before: a failed send cleared
                // the draft, restored it, and said nothing — the same silent
                // failure this PR set out to remove from the inbox.
                Text(error)
                    .font(.footnote)
                    .foregroundStyle(.white)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(Color.red.opacity(0.85))
            }

            Divider()

            ForEach(Array(vm.pending.enumerated()), id: \.element.storageKey) { index, item in
                Button(String(format: "chat_remove_attachment".localized, index + 1)) {
                    vm.pending.removeAll { $0.storageKey == item.storageKey }
                }
                .disabled(vm.attachmentBusy)
            }
            PhotosPicker(selection: $selectedPhoto, matching: .images, preferredItemEncoding: .compatible) {
                Label("chat_attach_photo".localized, systemImage: "photo")
            }
            .disabled(recording || vm.attachmentBusy || vm.pending.count >= 4)
            .onChange(of: selectedPhoto) { _, item in
                guard let item else { return }
                Task {
                    await vm.uploadPhoto { try await item.loadTransferable(type: ChatPhoto.self)?.bytes }
                    selectedPhoto = nil
                }
            }
            ChatVoiceButton(recording: $recording, enabled: !vm.attachmentBusy && vm.pending.count < 4) { data, seconds in
                Task { await vm.uploadMemo(data, seconds: seconds) }
            } onFailure: {
                vm.errorMessage = "chat_attachment_failed".localized
            }
            if vm.attachmentBusy { ProgressView() }
            HStack(spacing: 12) {
                TextField("chat_message_placeholder".localized, text: $vm.draft)
                    .disabled(vm.attachmentBusy)
                    .padding(10)
                    .background(Color(.systemGray6))
                    .cornerRadius(20)
                Button(action: { Task { await vm.send() } }) {
                    Image(systemName: "paperplane.fill").foregroundColor(.accentColor)
                }
                .accessibilityLabel(Text("send".localized))
                .disabled(recording || vm.attachmentBusy || (vm.draft.trimmingCharacters(in: .whitespaces).isEmpty && vm.pending.isEmpty))
            }
            .padding()
        }
        .navigationTitle(conversation.conversationUserName ?? "message".localized)
        .navigationBarTitleDisplayMode(.inline)
        .task { await vm.load() }
    }
}

struct MessageBubble: View {
    let message: ChatMessageDTO
    let isOwn: Bool

    var body: some View {
        HStack {
            if isOwn { Spacer(minLength: 40) }
            VStack(alignment: isOwn ? .trailing : .leading, spacing: 6) {
                // A clinician's wound photo or voice note used to render as
                // an empty bubble: the field was never decoded.
                ForEach(Array(message.attachmentList.enumerated()), id: \.offset) { _, attachment in
                    ChatAttachmentView(attachment: attachment)
                }
                // Content is null for an attachment-only message; no empty bubble.
                if let text = message.displayText {
                    Text(text)
                        .padding(12)
                        .background(isOwn ? Color("BrandPrimary") : Color(.systemGray5))
                        .foregroundColor(isOwn ? .white : .primary)
                        .cornerRadius(16)
                }
            }
            if !isOwn { Spacer(minLength: 40) }
        }
    }
}

@MainActor
final class MessageThreadViewModel: ObservableObject {
    @Published var messages: [ChatMessageDTO] = []
    @Published var draft: String = ""
    @Published var isLoading = false
    @Published var errorMessage: String?

    /// The other participant. The backend keys chat history by the two user
    /// ids, so this is what identifies the conversation.
    let otherUserId: String

    /// Was hard-coded to nil, so `isOwn` was false for every bubble and the
    /// patient could not tell their own messages from the clinician's.
    var currentUserId: String? { AuthManager.shared.currentUserId }

    @Published var pending: [UploadedChatAttachment] = []
    @Published var attachmentBusy = false
    private let client: APIClient

    init(otherUserId: String, client: APIClient = .shared, initialDraft: String = "") {
        self.client = client
        self.otherUserId = otherUserId
        self.draft = initialDraft
    }

    private var latestLoad = UUID()

    func load() async {
        let request = UUID()
        latestLoad = request
        isLoading = true
        errorMessage = nil
        defer { if request == latestLoad { isLoading = false } }

        guard let userId = await AuthManager.shared.ensureUserId() else {
            guard request == latestLoad else { return }
            messages = []
            errorMessage = "error_not_signed_in".localized
            return
        }
        do {
            let page: [ChatMessageDTO] = try await APIClient.shared.chatRows(
                APIEndpoints.chatHistory(userId: userId, otherUserId: otherUserId)
            )
            // The endpoint returns newest first; the transcript reads oldest
            // first and scrolls to the bottom.
            guard request == latestLoad else { return }
            messages = Array(page.reversed())
            await markRead(userId: userId)
        } catch {
            guard !MessagesViewModel.isCancellation(error) else { return }
            guard request == latestLoad else { return }
            messages = []
            errorMessage = error.localizedDescription
        }
    }

    /// What the other party sent is now read. Without this the unread badge
    /// never cleared, and `chat/unread-count` — which also feeds the portal
    /// topbar — stayed inflated for this patient. Best effort: a failure
    /// leaves the badge, which is all it can cost.
    private func markRead(userId: String) async {
        try? await APIClient.shared.sendNoContent(
            .PUT,
            path: APIEndpoints.chatMarkRead(senderId: otherUserId, recipientId: userId)
        )
    }

    func uploadPhoto(_ read: () async throws -> Data?) async {
        guard !attachmentBusy, pending.count < 4 else { return }
        attachmentBusy = true
        errorMessage = nil
        defer { attachmentBusy = false }
        do {
            guard let data = try await read(), data.count <= ChatPhoto.maxBytes,
                  let kind = ChatPhoto.imageKind(data),
                  ["jpg", "png", "webp"].contains(kind.ext) else { throw ChatPhotoError.invalid }
            let descriptor: UploadedChatAttachment = try await client.uploadMultipart(
                "/files/chat-attachments", fileData: data, fileName: "photo.\(kind.ext)",
                mimeType: kind.mimeType, fields: ["kind": "PHOTO"])
            guard !descriptor.storageKey.isEmpty, descriptor.kind == "PHOTO" else { throw ChatPhotoError.invalid }
            pending.append(descriptor)
        } catch { errorMessage = error.localizedDescription }
    }

    func uploadMemo(_ data: Data, seconds: Int) async {
        guard !attachmentBusy, pending.count < 4 else { return }
        attachmentBusy = true
        errorMessage = nil
        defer { attachmentBusy = false }
        do {
            guard (1...90).contains(seconds), !data.isEmpty, data.count <= 5 * 1024 * 1024 else {
                throw ChatPhotoError.invalid
            }
            let descriptor: UploadedChatAttachment = try await client.uploadMultipart(
                "/files/chat-attachments", fileData: data, fileName: "memo.m4a", mimeType: "audio/mp4",
                fields: ["kind": "AUDIO", "durationSeconds": String(seconds)])
            guard !descriptor.storageKey.isEmpty, descriptor.kind == "AUDIO", descriptor.durationSeconds == seconds
            else { throw ChatPhotoError.invalid }
            pending.append(descriptor)
        } catch { errorMessage = error.localizedDescription }
    }

    func send() async {
        let text = draft.trimmingCharacters(in: .whitespaces)
        guard !attachmentBusy, !text.isEmpty || !pending.isEmpty else { return }
        attachmentBusy = true
        defer { attachmentBusy = false }

        // Cleared on every attempt: otherwise one failed send pinned the red
        // banner above the composer for the rest of the session, including
        // over messages that then sent fine.
        errorMessage = nil
        do {
            let sent: ChatMessageDTO = try await client.post(
                APIEndpoints.chatSend,
                body: SendChatMessageRequest(recipientId: otherUserId, content: text, attachments: pending.isEmpty ? nil : pending)
            )
            messages.append(sent)
            pending.removeAll()
            draft = ""
        } catch {
            // Put the text back so a failed send does not lose what was typed.

            errorMessage = error.localizedDescription
        }
    }
}

// MARK: - Compose

/// A clinician the patient can start a conversation with.
// Internal, not private: `ComposeMessageViewModel.recipients` is an
// `@Published` property and `send(to:body:)` takes one, both internal,
// so a private type here is rejected with "property must be declared
// fileprivate because its type uses a private type".
struct ChatRecipient: Identifiable, Hashable {
    let id: String          // user id — the recipient /chat/send expects
    let name: String
    let subtitle: String?
}

/// Starting a NEW conversation.
///
/// There is no endpoint that lists "people this patient may message", so the
/// recipients are assembled the way the web portal's picker does: the care
/// team (`/me/patient/care-team`, where a clinician is `doctorUserId` — the
/// entry's own `id` is the care-team link and cannot address a message) plus
/// the clinicians of the patient's appointments (`staffUserId`). Deduplicated
/// by user id, without the patient themselves; each source may fail on its
/// own and the other still shows.
struct ComposeMessageView: View {
    @Environment(\.dismiss) private var dismiss
    @StateObject private var vm = ComposeMessageViewModel()
    @State private var selected: ChatRecipient?
    @State private var attachmentThread: ChatConversationDTO?
    @State private var attachmentDraft = ""
    @State private var messageBody = ""

    var body: some View {
        NavigationStack {
            Form {
                Section("to".localized) {
                    if vm.isLoading {
                        HStack { ProgressView(); Text("loading".localized) }
                    } else if vm.recipients.isEmpty {
                        Text("no_message_recipients".localized)
                            .foregroundStyle(.secondary)
                    } else {
                        Picker("to".localized, selection: $selected) {
                            Text("—").tag(ChatRecipient?.none)
                            ForEach(vm.recipients) { person in
                                Text(person.name).tag(ChatRecipient?.some(person))
                            }
                        }
                    }
                }
                Section("message".localized) {
                    TextEditor(text: $messageBody).frame(minHeight: 120)
                    if let selected {
                        Button("chat_add_attachments".localized) {
                            attachmentDraft = messageBody
                            messageBody = ""
                            attachmentThread = ChatConversationDTO(conversationUserId: selected.id,
                                conversationUserName: selected.name, lastMessageContent: nil,
                                lastMessageTimestamp: nil, hospitalId: nil, lastMessageRead: nil, unreadCount: nil)
                        }
                    }
                }
                if let warning = vm.recipientsWarning {
                    Section { Text(warning).foregroundStyle(.orange) }
                }
                if let error = vm.errorMessage {
                    Section { Text(error).foregroundStyle(.red) }
                }
            }
            .navigationDestination(item: $attachmentThread) { person in
                MessageThreadView(conversation: person, initialDraft: attachmentDraft)
            }
            .navigationTitle("new_message".localized)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("cancel".localized) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("send".localized) {
                        Task {
                            // Only dismiss once the message is actually
                            // accepted. The previous version dismissed
                            // unconditionally and never called the API.
                            if await vm.send(to: selected, body: messageBody) {
                                dismiss()
                            }
                        }
                    }
                    .disabled(selected == nil
                              || messageBody.trimmingCharacters(in: .whitespaces).isEmpty
                              || vm.isSending)
                }
            }
            .task { await vm.loadRecipients() }
        }
    }
}

/// A clinician as a possible recipient, before merging.
struct ClinicianCandidate: Equatable {
    let userId: String?
    let name: String?
    let hospitalName: String?
}

extension ChatRecipient {
    /// Care team first, then appointments, as the portal's picker orders
    /// them. First occurrence of a user id wins; entries without a user id or
    /// a name are skipped, and so is the patient's own id.
    static func merge(careTeam: [ClinicianCandidate],
                      appointments: [ClinicianCandidate],
                      excluding ownUserId: String?) -> [ChatRecipient] {
        var seen = Set<String>()
        if let ownUserId, !ownUserId.isEmpty { seen.insert(ownUserId) }
        var out: [ChatRecipient] = []
        for candidate in careTeam + appointments {
            guard let userId = candidate.userId?.trimmingCharacters(in: .whitespaces), !userId.isEmpty,
                  let name = candidate.name?.trimmingCharacters(in: .whitespaces), !name.isEmpty,
                  !seen.contains(userId) else { continue }
            seen.insert(userId)
            out.append(ChatRecipient(id: userId, name: name, subtitle: candidate.hospitalName))
        }
        return out
    }
}

extension CareTeamDTO {
    /// The current primary-care clinician and the history, as recipients.
    /// `doctorUserId` is the user id `/chat/send` needs; the entry `id` is
    /// the care-team link and is never used here.
    var clinicianCandidates: [ClinicianCandidate] {
        let entries = (primaryCare.map { [$0] } ?? []) + (primaryCareHistory ?? [])
        return entries.map {
            ClinicianCandidate(userId: $0.doctorUserId, name: $0.doctorDisplay, hospitalName: $0.hospitalName)
        }
    }
}

@MainActor
final class ComposeMessageViewModel: ObservableObject {
    @Published var recipients: [ChatRecipient] = []
    @Published var isLoading = false
    @Published var isSending = false
    @Published var errorMessage: String?
    /// One source failed: the list may be incomplete.
    @Published var recipientsWarning: String?

    func loadRecipients() async {
        isLoading = true
        errorMessage = nil
        recipientsWarning = nil
        defer { isLoading = false }

        async let careTeamResult = Self.careTeamClinicians()
        async let appointmentResult = Self.appointmentClinicians()
        let (careTeam, appointments) = await (careTeamResult, appointmentResult)

        let ownId = await AuthManager.shared.ensureUserId()
        recipients = ChatRecipient.merge(careTeam: careTeam ?? [],
                                         appointments: appointments ?? [],
                                         excluding: ownId)
        switch (careTeam == nil, appointments == nil) {
        case (true, true):
            errorMessage = "chat_recipients_load_failed".localized
        case (true, false), (false, true):
            recipientsWarning = "chat_recipients_partial_load".localized
        case (false, false):
            break
        }
    }

    /// Nil when the request failed, so the caller can tell "none" from "error".
    private static func careTeamClinicians() async -> [ClinicianCandidate]? {
        do {
            let team: CareTeamDTO = try await APIClient.shared.get(APIEndpoints.careTeam)
            return team.clinicianCandidates
        } catch {
            return nil
        }
    }

    private static func appointmentClinicians() async -> [ClinicianCandidate]? {
        do {
            let appointments: [AppointmentDTO] = try await APIClient.shared.get(
                APIEndpoints.appointments,
                queryItems: [URLQueryItem(name: "page", value: "0"),
                             URLQueryItem(name: "size", value: "50")]
            )
            return appointments.map {
                ClinicianCandidate(userId: $0.staffUserId, name: $0.staffName, hospitalName: $0.hospitalName)
            }
        } catch {
            return nil
        }
    }

    /// Returns true when the message was accepted by the server.
    func send(to recipient: ChatRecipient?, body: String) async -> Bool {
        let text = body.trimmingCharacters(in: .whitespaces)
        guard let recipient, !text.isEmpty else { return false }
        isSending = true
        errorMessage = nil
        defer { isSending = false }
        do {
            let _: ChatMessageDTO = try await APIClient.shared.post(
                APIEndpoints.chatSend,
                body: SendChatMessageRequest(recipientId: recipient.id, content: text)
            )
            return true
        } catch {
            errorMessage = error.localizedDescription
            return false
        }
    }
}
