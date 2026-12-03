import SwiftUI

struct AccountIdentity: Decodable {
    let id: String
    let username: String?
    let firstName: String?
    let lastName: String?
}

struct AccountNames: Encodable {
    let firstName: String?
    let lastName: String?
}

struct OwnAccountService {
    var client = APIClient.shared

    func read(id: String) async throws -> AccountIdentity {
        try await client.get(APIEndpoints.profile)
    }

    func save(id: String, names: AccountNames) async throws -> AccountIdentity {
        try await client.put(APIEndpoints.updateProfile, body: names)
    }
}
