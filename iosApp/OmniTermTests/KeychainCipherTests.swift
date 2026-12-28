import OmniTermShared
import Security
import XCTest

@testable import OmniTerm

/// Saved secrets against the simulator's real Keychain, each test under its own service name.
final class KeychainCipherTests: XCTestCase {
    private let service = "com.jetsetslow.omniterm.tests.\(UUID().uuidString)"
    private var query: [CFString: Any] { [kSecClass: kSecClassGenericPassword, kSecAttrService: service] }

    override func tearDown() {
        SecItemDelete(query as CFDictionary)
        super.tearDown()
    }

    func testASecretOpensAgainAfterTheAppRestarts() throws {
        let stored = try XCTUnwrap(DeviceCipherKt.secretText(cipher: KeychainCipher(service: service)).encrypt(value: "pä ss 1"))
        XCTAssertTrue(stored.hasPrefix("enc:v1:"))
        // A new instance has nothing cached: it reads the key from the Keychain.
        XCTAssertEqual(DeviceCipherKt.secretText(cipher: KeychainCipher(service: service)).decrypt(value: stored), "pä ss 1")
    }

    func testTheSameSecretIsNeverSealedTheSameWay() throws {
        let cipher = KeychainCipher(service: service)
        let plain = Data("x".utf8)
        XCTAssertNotEqual(try XCTUnwrap(cipher.seal(plain: plain)), try XCTUnwrap(cipher.seal(plain: plain)))
    }

    func testChangedBytesAndAnotherDevicesKeyAreRefused() throws {
        let cipher = KeychainCipher(service: service)
        var sealed = try XCTUnwrap(cipher.seal(plain: Data("x".utf8)))
        sealed[sealed.count - 1] ^= 1
        XCTAssertNil(cipher.unseal(sealed: sealed))
        XCTAssertNil(cipher.unseal(sealed: Data([1, 2, 3])))
        let other = KeychainCipher(service: service + ".other")
        defer { SecItemDelete([kSecClass: kSecClassGenericPassword, kSecAttrService: service + ".other"] as CFDictionary) }
        XCTAssertNil(cipher.unseal(sealed: try XCTUnwrap(other.seal(plain: Data("x".utf8)))))
    }

    func testOpeningNeverMakesAKeyAndTheKeyStaysOnThisDevice() throws {
        XCTAssertNil(KeychainCipher(service: service).unseal(sealed: Data(count: 40)))
        XCTAssertEqual(SecItemCopyMatching(query as CFDictionary, nil), errSecItemNotFound)

        XCTAssertNotNil(KeychainCipher(service: service).seal(plain: Data("x".utf8)))
        var found: CFTypeRef?
        XCTAssertEqual(SecItemCopyMatching(query.merging([kSecReturnAttributes: true]) { $1 } as CFDictionary, &found), errSecSuccess)
        let attributes = try XCTUnwrap(found as? [String: Any])
        XCTAssertEqual(attributes[kSecAttrAccessible as String] as? String, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly as String)
    }
}
