import CryptoKit
import Foundation
import OmniTermShared
import Security
import os

/// Seals saved passwords and keys with AES-256-GCM. The key is in the Keychain: it stays on this
/// device (no iCloud, no device backup) and can be used from the first unlock after a restart.
final class KeychainCipher: DeviceCipher {
    private static let log = Logger(subsystem: "com.jetsetslow.omniterm", category: "KeychainCipher")
    private let service: String
    private let lock = NSLock()
    private var cachedKey: SymmetricKey?

    init(service: String = "com.jetsetslow.omniterm.secrets") {
        self.service = service
    }

    /// The 12-byte nonce, the ciphertext and the 16-byte tag, in the order Android stores them.
    func seal(plain: Data) -> Data? {
        guard let key = loadKey(createIfMissing: true) else { return nil }
        return try? AES.GCM.seal(plain, using: key).combined
    }

    func unseal(sealed: Data) -> Data? {
        // A missing key is not replaced here: a new one could not open anything.
        guard let key = loadKey(createIfMissing: false), let box = try? AES.GCM.SealedBox(combined: sealed) else { return nil }
        return try? AES.GCM.open(box, using: key)
    }

    private func loadKey(createIfMissing: Bool) -> SymmetricKey? {
        lock.lock()
        defer { lock.unlock() }
        if let cachedKey { return cachedKey }
        var (status, key) = read()
        // Only "not found" makes a new key. A locked Keychain answers with another status, and a
        // second key would leave every saved secret unreadable.
        if status == errSecItemNotFound, createIfMissing {
            let fresh = SymmetricKey(size: .bits256)
            status = add(fresh)
            key = status == errSecSuccess ? fresh : nil
            if status == errSecDuplicateItem { (status, key) = read() }
        }
        if key == nil { Self.log.error("No key for saved secrets, Keychain status \(status, privacy: .public)") }
        cachedKey = key
        return key
    }

    private var item: [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: "aes-256-gcm"]
    }

    private func read() -> (OSStatus, SymmetricKey?) {
        var found: CFTypeRef?
        let query = item.merging([kSecReturnData: true, kSecMatchLimit: kSecMatchLimitOne]) { $1 }
        let status = SecItemCopyMatching(query as CFDictionary, &found)
        guard status == errSecSuccess, let data = found as? Data, data.count == 32 else { return (status, nil) }
        return (status, SymmetricKey(data: data))
    }

    private func add(_ key: SymmetricKey) -> OSStatus {
        let new = item.merging([
            kSecValueData: key.withUnsafeBytes { Data($0) },
            kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]) { $1 }
        return SecItemAdd(new as CFDictionary, nil)
    }
}
