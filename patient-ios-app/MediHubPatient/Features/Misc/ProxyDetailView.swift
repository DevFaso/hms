import SwiftUI

struct ProxyDetailView: View {
    @ObservedObject var family: FamilyAccessViewModel
    let id: String?
    let isGrantor: Bool

    var body: some View {
        if let id, let row = (isGrantor ? family.grantedByMe : family.accessIHave).first(where: { $0.id == id }) {
            ProxyDetailContent(proxy: row, isGrantor: isGrantor,
                               revokeAction: isGrantor && row.revocableByMe == true ? { Task { await family.revoke(proxyId: id) } } : nil)
        } else if let reason = family.errorMessage {
            Text(reason)
        }
    }
}

private struct ProxyDetailContent: View {
    let proxy: ProxyResponse
    /// true when viewing from "Granted by Me" (grantor perspective)
    let isGrantor: Bool
    var revokeAction: (() -> Void)?

    var body: some View {
        ScrollView {
            VStack(spacing: 20) {
                // ── Header ──
                statusHeader

                // ── Person Info ──
                detailCard(title: isGrantor ? "screen_proxy_user".localized : "screen_grantor".localized, icon: "person.fill") {
                    if isGrantor {
                        detailRow(label: "name_label".localized, value: proxy.proxyDisplayName ?? proxy.proxyUsername)
                        detailRow(label: "username_label".localized, value: proxy.proxyUsername)
                    } else {
                        detailRow(label: "name_label".localized, value: proxy.grantorName)
                    }
                    detailRow(label: "relationship".localized, value: EnumLabel.label(.relationship, proxy.relationship, rawFallback: true))
                }

                // ── Permissions ──
                detailCard(title: "permissions".localized, icon: "lock.shield") {
                    if proxy.permissionsList.isEmpty {
                        HStack {
                            Image(systemName: "exclamationmark.triangle")
                                .foregroundColor(.orange)
                            Text("family_no_permissions".localized)
                                .font(.subheadline)
                                .foregroundColor(.secondary)
                        }
                    } else {
                        ForEach(proxy.permissionsList, id: \.self) { perm in
                            HStack(spacing: 10) {
                                Image(systemName: permissionIcon(perm))
                                    .foregroundColor(.accentColor)
                                    .frame(width: 24)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(permissionTitle(perm))
                                        .font(.subheadline).bold()
                                    Text(permissionDescription(perm))
                                        .font(.caption)
                                        .foregroundColor(.secondary)
                                }
                                Spacer()
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundColor(.green)
                            }
                            .padding(.vertical, 4)
                        }
                    }
                }

                // ── Dates ──
                detailCard(title: "screen_timeline".localized, icon: "clock") {
                    if let created = proxy.createdAt {
                        detailRow(label: "screen_granted".localized, value: formatDateTime(created))
                    }
                    if let expires = proxy.expiresAt {
                        detailRow(label: "screen_expires".localized, value: formatDateTime(expires))
                        if isExpiringSoon(expires) {
                            HStack(spacing: 4) {
                                Image(systemName: "exclamationmark.triangle.fill")
                                    .foregroundColor(.orange)
                                    .font(.caption)
                                Text("family_expiring_soon".localized)
                                    .font(.caption).bold()
                                    .foregroundColor(.orange)
                            }
                        }
                    } else {
                        detailRow(label: "screen_expires".localized, value: "screen_no_expiry_set".localized)
                    }
                    if let revoked = proxy.revokedAt {
                        detailRow(label: "enum_proxy_status_revoked".localized, value: formatDateTime(revoked))
                    }
                }

                // ── What this grant lets me open (proxy perspective) ──
                // The backend also refuses a grant past its expiry, so an
                // ACTIVE-but-expired one gets no links that can only 403.
                if !isGrantor, proxy.status?.uppercased() == "ACTIVE", !isExpired(proxy.expiresAt),
                   let patientId = proxy.grantorPatientId {
                    detailCard(title: "proxy_data_open".localized, icon: "folder.fill") {
                        let kinds = ProxyDataKind.allowed(by: proxy.permissionsList)
                        if kinds.isEmpty {
                            Text("proxy_data_no_viewable".localized)
                                .font(.subheadline).foregroundColor(.secondary)
                        }
                        ForEach(kinds) { kind in
                            NavigationLink {
                                ProxyDataView(patientId: patientId,
                                              patientName: proxy.grantorName ?? "",
                                              kind: kind)
                            } label: {
                                HStack(spacing: 10) {
                                    Image(systemName: kind.icon)
                                        .foregroundColor(.accentColor)
                                        .frame(width: 24)
                                    Text(kind.titleKey.localized).font(.subheadline)
                                    Spacer()
                                    Image(systemName: "chevron.right")
                                        .font(.caption).foregroundColor(.secondary)
                                }
                                .padding(.vertical, 6)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                // ── Notes ──
                if let notes = proxy.notes, !notes.isEmpty {
                    detailCard(title: "notes".localized, icon: "note.text") {
                        Text(notes)
                            .font(.subheadline)
                            .foregroundColor(.primary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }

                // ── Revoke Button ──
                if isGrantor, proxy.status?.uppercased() == "ACTIVE", let revoke = revokeAction {
                    Button(role: .destructive) {
                        revoke()
                    } label: {
                        HStack {
                            Image(systemName: "xmark.shield")
                            Text("revoke_access".localized)
                        }
                        .font(.headline)
                        .frame(maxWidth: .infinity)
                        .padding()
                        .background(Color.red.opacity(0.1))
                        .foregroundColor(.red)
                        .cornerRadius(12)
                    }
                    .padding(.top, 8)
                }
            }
            .padding()
        }
        .background(Color(.systemGroupedBackground))
        .navigationTitle("family_access_details".localized)
        .navigationBarTitleDisplayMode(.inline)
    }

    // MARK: - Status Header

    private var statusHeader: some View {
        VStack(spacing: 12) {
            ZStack {
                Circle()
                    .fill(statusColor.opacity(0.15))
                    .frame(width: 64, height: 64)
                Image(systemName: isGrantor ? "person.badge.key" : "key.fill")
                    .font(.system(size: 28))
                    .foregroundColor(statusColor)
            }

            Text(isGrantor
                ? (proxy.proxyDisplayName ?? proxy.proxyUsername ?? "disclosures_role_user".localized)
                : (proxy.grantorName ?? "patient".localized))
                .font(.title2).bold()

            if let relationship = proxy.relationship {
                Text(EnumLabel.text(.relationship, relationship, rawFallback: true))
                    .font(.subheadline)
                    .foregroundColor(.secondary)
            }

            StatusBadge(
                text: EnumLabel.text(.proxyStatus, proxy.status ?? "ACTIVE"),
                color: proxy.status?.uppercased() == "ACTIVE" ? "green" : "gray"
            )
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
                        .frame(width: 90, alignment: .leading)
                    Text(val)
                        .font(.subheadline)
                        .foregroundColor(.primary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
    }

    // MARK: - Helpers

    private var statusColor: Color {
        switch proxy.status?.uppercased() {
        case "ACTIVE": .green
        case "REVOKED": .red
        case "EXPIRED": .orange
        default: .gray
        }
    }

    private func permissionIcon(_ perm: String) -> String {
        switch perm.uppercased() {
        case "VIEW_RECORDS": "doc.text.fill"
        case "VIEW_APPOINTMENTS": "calendar"
        case "VIEW_MEDICATIONS": "pills.fill"
        case "VIEW_LAB_RESULTS": "testtube.2"
        case "VIEW_BILLING": "creditcard.fill"
        default: "eye.fill"
        }
    }

    private func permissionTitle(_ perm: String) -> String {
        EnumLabel.text(.proxyPermission, perm)
    }

    private func permissionDescription(_ perm: String) -> String {
        switch perm.uppercased() {
        case "VIEW_RECORDS": "screen_access_to_medical_records_and_health_summary".localized
        case "VIEW_APPOINTMENTS": "screen_view_upcoming_and_past_appointments".localized
        case "VIEW_MEDICATIONS": "screen_view_current_medications_and_prescriptions".localized
        case "VIEW_LAB_RESULTS": "screen_view_lab_test_results".localized
        case "VIEW_BILLING": "screen_view_invoices_and_payment_history".localized
        default: "screen_general_access_permission".localized
        }
    }

    private func formatDateTime(_ isoString: String) -> String {
        let prefix = String(isoString.prefix(10))
        let formatter = DateFormatter()
        formatter.dateFormat = "yyyy-MM-dd"
        if let date = formatter.date(from: prefix) {
            formatter.locale = Locale(identifier: LocalizationManager.shared.currentLanguage)
            formatter.dateStyle = .medium
            formatter.timeStyle = .none
            return formatter.string(from: date)
        }
        return prefix
    }

    /// True once the expiry instant has passed, which is when the backend
    /// starts refusing the grant; a missing or unparseable expiry never
    /// expires here (the server still decides). Parsed as ISO 8601 with a
    /// fixed Gregorian calendar, so a Buddhist or Japanese device calendar
    /// cannot misread the year.
    private func isExpired(_ isoString: String?) -> Bool {
        guard let isoString else { return false }
        let withFraction = ISO8601DateFormatter()
        withFraction.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let plain = ISO8601DateFormatter()
        plain.formatOptions = [.withInternetDateTime]
        if let instant = withFraction.date(from: isoString) ?? plain.date(from: isoString) {
            return instant < Date()
        }
        // A bare local date-time (no zone) or a bare date: fixed calendar and locale.
        let local = DateFormatter()
        local.calendar = Calendar(identifier: .iso8601)
        local.locale = Locale(identifier: "en_US_POSIX")
        for format in ["yyyy-MM-dd'T'HH:mm:ss.SSS", "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd"] {
            local.dateFormat = format
            if let date = local.date(from: isoString) {
                // A bare date means the whole day is still valid.
                let end = format == "yyyy-MM-dd" ? date.addingTimeInterval(86_400) : date
                return end < Date()
            }
        }
        return false
    }

    private func isExpiringSoon(_ isoString: String) -> Bool {
        let prefix = String(isoString.prefix(10))
        let formatter = DateFormatter()
        formatter.dateFormat = "yyyy-MM-dd"
        guard let expiryDate = formatter.date(from: prefix) else { return false }
        let daysUntilExpiry = Calendar.current.dateComponents([.day], from: Date(), to: expiryDate).day ?? 0
        return daysUntilExpiry >= 0 && daysUntilExpiry <= 30
    }
}
