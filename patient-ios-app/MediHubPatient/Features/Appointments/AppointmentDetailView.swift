import SwiftUI

struct AppointmentDetailView: View {
    let appointment: AppointmentDTO
    /// Called once a pre-check-in succeeded, so the list that pushed this view can reload.
    var onPreCheckedIn: (() -> Void)? = nil
    @State private var showPreCheckIn = false
    @State private var checkedInHere = false

    /// The server's pre-check-in window: from this many days before the visit to the day itself.
    private static let preCheckInWindowDays = 7

    var body: some View {
        ScrollView {
            VStack(spacing: 20) {
                // ── Status Header ──
                statusHeader

                // ── Pre-check-in, as on the web ──
                preCheckInCard

                // ── Doctor & Hospital ──
                detailCard(title: "provider".localized, icon: "stethoscope") {
                    detailRow(label: "doctor".localized, value: appointment.staffName)
                    detailRow(label: "email".localized, value: appointment.staffEmail)
                    detailRow(label: "hospital".localized, value: appointment.hospitalName)
                    detailRow(label: "address".localized, value: appointment.hospitalAddress)
                }

                // ── Schedule ──
                detailCard(title: "schedule".localized, icon: "calendar") {
                    detailRow(label: "date".localized, value: formatDate(appointment.appointmentDate))
                    detailRow(label: "time".localized, value: appointment.timeRange)
                }

                // ── Visit Details ──
                if appointment.reason != nil || appointment.notes != nil || appointment.treatmentName != nil {
                    detailCard(title: "visit_details".localized, icon: "doc.text") {
                        if let reason = appointment.reason, !reason.isEmpty {
                            detailRow(label: "reason".localized, value: reason)
                        }
                        if let notes = appointment.notes, !notes.isEmpty {
                            detailRow(label: "notes".localized, value: notes)
                        }
                        if let treatment = appointment.treatmentName, !treatment.isEmpty {
                            detailRow(label: "screen_treatment".localized, value: treatment)
                            if let desc = appointment.treatmentDescription, !desc.isEmpty {
                                detailRow(label: "screen_description".localized, value: desc)
                            }
                        }
                    }
                }

                // ── Patient Info ──
                detailCard(title: "patient".localized, icon: "person.fill") {
                    detailRow(label: "name_label".localized, value: appointment.patientName)
                    detailRow(label: "email".localized, value: appointment.patientEmail)
                    detailRow(label: "phone".localized, value: appointment.patientPhone)
                }

                // ── Record Info ──
                detailCard(title: "screen_record".localized, icon: "info.circle") {
                    if let createdBy = appointment.createdByName, !createdBy.isEmpty {
                        detailRow(label: "screen_created_by".localized, value: createdBy)
                    }
                    detailRow(label: "screen_created".localized, value: formatDateTime(appointment.createdAt))
                    if appointment.updatedAt != appointment.createdAt {
                        detailRow(label: "screen_updated".localized, value: formatDateTime(appointment.updatedAt))
                    }
                }
            }
            .padding()
        }
        .background(Color(.systemGroupedBackground))
        // On the screen, not on the button branch: success swaps that branch
        // for the "completed" row while the sheet is still dismissing.
        .sheet(isPresented: $showPreCheckIn) {
            PreCheckInView(appointment: appointment) {
                checkedInHere = true
                onPreCheckedIn?()
            }
        }
        .navigationTitle("appointment_details".localized)
        .navigationBarTitleDisplayMode(.inline)
    }

    // MARK: - Pre-check-in

    private var daysUntilVisit: Int? {
        guard let text = appointment.appointmentDate, text.count >= 10 else { return nil }
        let fmt = DateFormatter()
        fmt.calendar = Calendar(identifier: .iso8601)
        fmt.locale = Locale(identifier: "en_US_POSIX")
        fmt.dateFormat = "yyyy-MM-dd"
        guard let day = fmt.date(from: String(text.prefix(10))) else { return nil }
        let today = Calendar.current.startOfDay(for: Date())
        return Calendar.current.dateComponents([.day], from: today, to: Calendar.current.startOfDay(for: day)).day
    }

    @ViewBuilder
    private var preCheckInCard: some View {
        let status = appointment.status?.uppercased() ?? ""
        if status == "SCHEDULED" || status == "CONFIRMED" {
            if checkedInHere || appointment.preCheckedIn == true {
                HStack {
                    Image(systemName: "checkmark.circle.fill").foregroundColor(.green)
                    Text("pre_checkin_done".localized).fontWeight(.medium)
                    Spacer()
                }
                .padding()
                .background(Color(.secondarySystemGroupedBackground))
                .cornerRadius(12)
            } else {
                // The server accepts it from seven days before the visit to the
                // day itself; outside that the button waits rather than sending
                // a request that can only be refused.
                let days = daysUntilVisit
                let inWindow = days.map { (0...Self.preCheckInWindowDays).contains($0) } ?? false
                VStack(spacing: 6) {
                    Button {
                        showPreCheckIn = true
                    } label: {
                        Label("pre_checkin_online".localized, systemImage: "checklist")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(!inWindow)
                    if !inWindow {
                        Text(days.map { $0 < 0 } == true
                             ? "pre_checkin_closed".localized
                             : String(format: "pre_checkin_window".localized, Self.preCheckInWindowDays))
                            .font(.caption).foregroundColor(.secondary)
                    }
                }
            }
        }
    }

    // MARK: - Status Header

    private var statusHeader: some View {
        VStack(spacing: 12) {
            ZStack {
                Circle()
                    .fill(statusSwiftColor.opacity(0.15))
                    .frame(width: 64, height: 64)
                Image(systemName: statusIcon)
                    .font(.system(size: 28))
                    .foregroundColor(statusSwiftColor)
            }

            Text(appointment.statusDisplay)
                .font(.title3).bold()
                .foregroundColor(statusSwiftColor)

            if let doctor = appointment.staffName {
                Text(String(format: "screen_with".localized, doctor))
                    .font(.subheadline)
                    .foregroundColor(.secondary)
            }

            if let date = appointment.appointmentDate, let time = appointment.timeRange {
                Text("\(formatDate(date)) · \(time)")
                    .font(.subheadline)
                    .foregroundColor(.secondary)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 20)
        .background(
            RoundedRectangle(cornerRadius: 16)
                .fill(Color(.systemBackground))
                .shadow(color: .black.opacity(0.05), radius: 8, y: 2)
        )
    }

    // MARK: - Detail Card

    private func detailCard(title: String, icon: String, @ViewBuilder content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 6) {
                Image(systemName: icon)
                    .font(.subheadline)
                    .foregroundColor(.accentColor)
                Text(title)
                    .font(.subheadline).bold()
                    .foregroundColor(.primary)
            }
            .padding(.bottom, 2)

            content()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(
            RoundedRectangle(cornerRadius: 12)
                .fill(Color(.systemBackground))
                .shadow(color: .black.opacity(0.04), radius: 4, y: 1)
        )
    }

    // MARK: - Detail Row

    private func detailRow(label: String, value: String?) -> some View {
        Group {
            if let val = value, !val.isEmpty {
                HStack(alignment: .top) {
                    Text(label)
                        .font(.caption)
                        .foregroundColor(.secondary)
                        .frame(width: 80, alignment: .leading)
                    Text(val)
                        .font(.subheadline)
                        .foregroundColor(.primary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
    }

    // MARK: - Helpers

    private var statusSwiftColor: Color {
        switch appointment.status?.uppercased() {
        case "SCHEDULED", "CONFIRMED": .green
        case "PENDING": .yellow
        case "CANCELLED", "NO_SHOW": .red
        case "COMPLETED": .gray
        case "RESCHEDULED": .orange
        default: .blue
        }
    }

    private var statusIcon: String {
        switch appointment.status?.uppercased() {
        case "SCHEDULED", "CONFIRMED": "calendar.badge.checkmark"
        case "PENDING": "clock.badge.questionmark"
        case "CANCELLED": "calendar.badge.minus"
        case "NO_SHOW": "person.slash"
        case "COMPLETED": "checkmark.circle.fill"
        case "RESCHEDULED": "calendar.badge.clock"
        default: "calendar"
        }
    }

    private func formatDate(_ iso: String?) -> String {
        guard let iso else { return "—" }
        let inFmt = DateFormatter()
        inFmt.dateFormat = "yyyy-MM-dd"
        guard let date = inFmt.date(from: iso) else { return iso }
        let outFmt = DateFormatter()
        outFmt.locale = Locale(identifier: LocalizationManager.shared.currentLanguage)
        outFmt.dateStyle = .medium
        return outFmt.string(from: date)
    }

    private func formatDateTime(_ iso: String?) -> String {
        guard let iso else { return "—" }
        let inFmt = DateFormatter()
        inFmt.dateFormat = "yyyy-MM-dd'T'HH:mm:ss.SSSSSS"
        if let date = inFmt.date(from: iso) {
            let outFmt = DateFormatter()
            outFmt.locale = Locale(identifier: LocalizationManager.shared.currentLanguage)
            outFmt.dateStyle = .medium
            outFmt.timeStyle = .short
            return outFmt.string(from: date)
        }
        // Try without fractional seconds
        inFmt.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
        if let date = inFmt.date(from: String(iso.prefix(19))) {
            let outFmt = DateFormatter()
            outFmt.locale = Locale(identifier: LocalizationManager.shared.currentLanguage)
            outFmt.dateStyle = .medium
            outFmt.timeStyle = .short
            return outFmt.string(from: date)
        }
        return iso
    }
}
