import CoreText
import XCTest

/// The app draws in the same faces as on Android; a missing file would silently leave the system's.
final class BundledFontsTests: XCTestCase {
    func testEveryFaceIsInTheAppAndReadable() throws {
        for name in [
            "public_sans_regular", "public_sans_medium", "public_sans_semibold",
            "jetbrains_mono_regular", "jetbrains_mono_medium", "jetbrains_mono_bold",
        ] {
            let url = try XCTUnwrap(Bundle.main.url(forResource: name, withExtension: "ttf"), name)
            let faces = CTFontManagerCreateFontDescriptorsFromURL(url as CFURL) as? [CTFontDescriptor]
            XCTAssertEqual(faces?.count, 1, name)
        }
    }
}
