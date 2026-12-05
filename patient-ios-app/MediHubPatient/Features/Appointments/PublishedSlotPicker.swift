import SwiftUI

struct PublishedSlot: Decodable, Identifiable, Equatable {
    let slotId: String
    let staffId: String
    let staffName: String?
    let date: String
    let startTime: String
    let endTime: String
    var id: String { slotId }

    func booking(requestId: String, hospital: String, department: String, reason: String, notes: String) -> BookAppointmentRequest {
        let why = reason.trimmingCharacters(in: .whitespacesAndNewlines)
        let note = notes.trimmingCharacters(in: .whitespacesAndNewlines)
        return BookAppointmentRequest(bookingRequestId: requestId, hospitalId: hospital, departmentId: department,
            staffId: staffId, date: date, startTime: startTime, endTime: endTime,
            reason: why.isEmpty ? nil : why, notes: note.isEmpty ? nil : note)
    }
    var label: String {
        [String(startTime.prefix(5)) + " - " + String(endTime.prefix(5)), staffName].compactMap { $0 }.joined(separator: " / ")
    }
}

struct SlotQuery: Hashable {
    var hospital: String?
    var department: String?
    var staff: String?
    var appointment: String?
    let day: String

    init(hospital: String? = nil, department: String? = nil, staff: String? = nil, appointment: String? = nil, date: Date) {
        self.hospital = hospital
        self.department = department
        self.staff = staff?.isEmpty == false ? staff : nil
        self.appointment = appointment
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = .current
        formatter.dateFormat = "yyyy-MM-dd"
        day = formatter.string(from: date)
    }

    func load(client: APIClient = .shared) async throws -> [PublishedSlot] {
        let path: String
        var items = [URLQueryItem(name: "date", value: day)]
        if let appointment, !appointment.isEmpty {
            path = "/me/patient/appointments/\(appointment)/reschedule-slots"
        } else if let hospital, !hospital.isEmpty, let department, !department.isEmpty {
            path = "/me/patient/booking/hospitals/\(hospital)/departments/\(department)/slots"
            if let staff { items.append(URLQueryItem(name: "staffId", value: staff)) }
        } else { return [] }
        let rows: [PublishedSlot] = try await client.get(path, queryItems: items)
        return rows.filter { $0.date == day && (staff == nil || $0.staffId == staff) }
    }
}

struct SlotChoice: Equatable {
    let query: SlotQuery
    let slot: PublishedSlot
}

struct PublishedSlotPicker: View {
    let query: SlotQuery
    @Binding var choice: SlotChoice?
    @State private var rows: [PublishedSlot]?
    @State private var failed = false
    @State private var attempt = 0

    var body: some View {
        Group {
            if failed {
                Text("published_slots_failed".localized)
                Button("retry".localized) { attempt += 1 }
            } else if let rows {
                if rows.isEmpty { Text("published_slots_empty".localized) }
                else {
                    Menu {
                        ForEach(rows) { row in
                            Button(row.label) { choice = SlotChoice(query: query, slot: row) }
                        }
                    } label: {
                        Text(choice?.query == query ? choice?.slot.label ?? "" : "published_slots_select".localized)
                    }
                }
            } else { ProgressView() }
        }.task(id: attempt) {
            failed = false
            rows = nil
            choice = nil
            do {
                let result = try await query.load()
                try Task.checkCancellation()
                rows = result
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }
}
