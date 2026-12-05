import SwiftUI

enum MedicationHistory {
    static func medications(client: APIClient = .shared) async throws -> [MedicationDTO] {
        var rows: [MedicationDTO] = []
        var seen = Set<String>()
        var index = 0
        while true {
            let page: PageDTO<MedicationDTO> = try await client.get(APIEndpoints.medications + "/page",
                queryItems: [URLQueryItem(name: "page", value: String(index)), URLQueryItem(name: "size", value: "50")])
            guard page.number == index, let pages = page.totalPages else { throw APIError.unknown }
            rows.append(contentsOf: page.content.filter { row in row.id.map { seen.insert($0).inserted } ?? true })
            index += 1
            if index >= pages { return rows }
        }
    }

    static func refills(client: APIClient = .shared) async throws -> [RefillDTO] {
        var rows: [RefillDTO] = []
        var seen = Set<String>()
        var index = 0
        while true {
            let page: PageDTO<RefillDTO> = try await client.get(APIEndpoints.refills,
                queryItems: [URLQueryItem(name: "page", value: String(index)), URLQueryItem(name: "size", value: "50"),
                             URLQueryItem(name: "sort", value: "createdAt,desc")])
            guard page.number == index, let pages = page.totalPages else { throw APIError.unknown }
            rows.append(contentsOf: page.content.filter { row in row.id.map { seen.insert($0).inserted } ?? true })
            index += 1
            if index >= pages { return rows }
        }
    }
}

struct MedicationSafetyText: View {
    let medication: MedicationDTO
    var body: some View {
        if medication.asNeeded == true {
            if let hours = medication.prnMinIntervalHours, hours > 0 {
                Text(String(format: "med_safety_as_needed_interval".localized, hours))
            } else { Text("med_safety_as_needed".localized) }
        }
        if medication.refillable == false {
            switch medication.refillBlockedReason {
            case "CONTROLLED": Text("med_safety_not_refillable_controlled".localized)
            case "NOT_FILLED_YET": Text("med_safety_not_filled_yet".localized)
            default: Text("med_safety_not_refillable".localized)
            }
        }
        if let status = medication.refillRequestStatus { Text(RefillStatus(wire: status).localizedLabel) }
        if let notes = medication.refillProviderNotes, !notes.isEmpty { Text(notes) }
    }
}
