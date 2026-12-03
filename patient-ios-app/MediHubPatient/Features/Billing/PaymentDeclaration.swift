import Foundation

enum PaymentDeclaration {
    static let operators = ["ORANGE_MONEY", "MOOV_MONEY", "AUTRE"]

    static func error(amount: Double?, limit: Double, method: String, provider: String, reference: String, notes: String) -> String? {
        guard let amount, amount.isFinite, amount > 0, amount <= limit, amount <= 9_999_999_999, amount.rounded() == amount else {
            return "declaration_amount"
        }
        if method == "MOBILE_MONEY", !operators.contains(provider) { return "declaration_operator_required" }
        if method != "CASH", reference.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return "declaration_reference_required" }
        if reference.utf16.count > 120 || notes.utf16.count > 1000 { return "declaration_length" }
        if hasCardNumber(reference) || hasCardNumber(notes) { return "declaration_card" }
        return nil
    }

    private static func hasCardNumber(_ text: String) -> Bool {
        for match in text.matches(of: #/[0-9]+(?:[ -][0-9]+)*/#) {
            let groups = match.output.split { $0 == " " || $0 == "-" }
            for start in groups.indices {
                var digits = ""
                for group in groups[start...] {
                    digits += group
                    if digits.count > 19 { break }
                    if digits.count >= 13 && passesLuhn(digits) { return true }
                }
            }
        }
        return false
    }

    private static func passesLuhn(_ digits: String) -> Bool {
        var sum = 0
        for (index, digit) in digits.reversed().enumerated() {
            let value = (digit.wholeNumberValue ?? 0) * (index.isMultiple(of: 2) ? 1 : 2)
            sum += value > 9 ? value - 9 : value
        }
        return sum.isMultiple(of: 10)
    }
}
