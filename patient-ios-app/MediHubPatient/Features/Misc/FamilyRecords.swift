import Foundation

@MainActor
protocol FamilyRecordHolder: AnyObject {
    func clearFamilyRecords(reason: String?)
}

@MainActor
enum FamilyRecords {
    private static let holders = NSHashTable<AnyObject>.weakObjects()

    static func register(_ holder: FamilyRecordHolder) {
        holders.add(holder)
    }

    static func clear(reason: String? = nil) {
        URLCache.shared.removeAllCachedResponses()
        for case let holder as FamilyRecordHolder in holders.allObjects {
            holder.clearFamilyRecords(reason: reason)
        }
    }

    static func failure(_ error: Error) -> String {
        if case let APIError.httpError(status, message) = error {
            if status == 403 { clear(reason: message ?? "error_unknown".localized) }
            if let message, !message.isEmpty { return message }
            return "error_unknown".localized
        }
        return (error as? APIError)?.errorDescription ?? "error_unknown".localized
    }
}
