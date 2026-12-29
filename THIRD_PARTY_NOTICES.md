# Third-Party Notices

OmniTerm uses open-source libraries and assets. Third-party copyrights remain with their respective owners.

## Runtime Dependencies

- Android Open Source Project / Android SDK and AndroidX libraries: Apache License 2.0.
- Jetpack Compose, Material 3, Material Icons, Activity, Lifecycle, AppCompat, Core, Biometric, and Room: Apache License 2.0.
- Kotlin and kotlinx.coroutines: Apache License 2.0.
- JSch maintained fork (`com.github.mwiede:jsch`): BSD-style license.
- Bouncy Castle (`bcprov-jdk18on`): Bouncy Castle license.
- Yubico YubiKit for Android (`com.yubico.yubikit:android`, `fido`, `core`): Apache License 2.0.
- SLF4J API (`org.slf4j:slf4j-api`, used by YubiKit): MIT License.
- OkHttp and logging-interceptor: Apache License 2.0.
- Retrofit: Apache License 2.0.
- Moshi and Moshi Kotlin codegen: Apache License 2.0.
- smbj and smbj-rpc: Apache License 2.0.
- Apache Commons Net: Apache License 2.0.
- SNMP4J (`org.snmp4j:snmp4j`, Tools → SNMP devices): Apache License 2.0.
- AndroidX Browser: Apache License 2.0.
- JetBrains Markdown (`org.jetbrains:markdown`, the file editor's Markdown preview): Apache License 2.0.
- Google Play Billing, In-App Review, Mobile Ads, and User Messaging Platform libraries are distributed under their respective Google SDK terms and only ship in the Play Store flavor.

## Test And Build Dependencies

- JUnit: Eclipse Public License 1.0.
- AndroidX Test, Espresso, Runner, and Compose UI Test: Apache License 2.0.
- Robolectric: MIT License.
- Roborazzi: Apache License 2.0.
- Android Gradle Plugin, Kotlin Gradle plugins, and KSP: Apache License 2.0 unless otherwise noted by their upstream projects.
- govulncheck (`golang.org/x/vuln`, pinned in `tunnel/tools/go.mod`): BSD 3-Clause License, with Google's patent grant. A build check only; it never ships in the app. It reads the [Go vulnerability database](https://vuln.go.dev), run by the Go security team.

## Fonts And Assets

- JetBrains Mono font: SIL Open Font License 1.1. The copyright notice and full
  license are packaged in the app as `res/raw/font_licenses.txt`.
- Public Sans font (the app's text, Regular, Medium and SemiBold): SIL Open Font License 1.1,
  Copyright 2015 The Public Sans Project Authors. Public Sans is the U.S. General Services
  Administration's modified version of Libre Franklin; GSA's changes are dedicated to the public
  domain (CC0 1.0), and the combined font is used under the OFL. The copyright notice and full
  license are packaged in the app as `res/raw/font_licenses.txt`.
- Terminal colour schemes: xterm's 16 ANSI colours (MIT/X11 licence, https://invisible-island.net/xterm/)
  Solarized (MIT licence, Ethan Schoonover, https://ethanschoonover.com/solarized/), Gruvbox
  (MIT licence, Pavel Pertsev, https://github.com/morhetz/gruvbox), Nord (MIT licence, Arctic Ice
  Studio and Sven Greb, https://www.nordtheme.com), Dracula (MIT licence, Dracula Theme,
  https://draculatheme.com) and Catppuccin (MIT licence, Catppuccin,
  https://github.com/catppuccin/catppuccin), some of them lifted for contrast in text; the
  Console, light and High Contrast sets are OmniTerm's own, tuned from xterm's hues.
- Launcher icons and app artwork in this repository are project assets unless noted otherwise.

## Source Links

- AndroidX / Compose: https://developer.android.com/jetpack/androidx
- Kotlin: https://kotlinlang.org/
- kotlinx.coroutines: https://github.com/Kotlin/kotlinx.coroutines
- JSch maintained fork: https://github.com/mwiede/jsch
- govulncheck: https://pkg.go.dev/golang.org/x/vuln/cmd/govulncheck
- Go vulnerability database: https://vuln.go.dev
- Bouncy Castle: https://www.bouncycastle.org/
- OkHttp: https://square.github.io/okhttp/
- Retrofit: https://square.github.io/retrofit/
- Moshi: https://github.com/square/moshi
- smbj: https://github.com/hierynomus/smbj
- smbj-rpc: https://github.com/daveboy001/smbj-rpc
- Apache Commons Net: https://commons.apache.org/proper/commons-net/
- SNMP4J: https://www.snmp4j.org/
- Robolectric: https://robolectric.org/
- Roborazzi: https://github.com/takahirom/roborazzi
- JetBrains Mono: https://www.jetbrains.com/lp/mono/
- Public Sans: https://github.com/uswds/public-sans (fork of Libre Franklin, https://github.com/impallari/Libre-Franklin)
- Solarized: https://ethanschoonover.com/solarized/
- Gruvbox: https://github.com/morhetz/gruvbox
- Nord: https://www.nordtheme.com
- Dracula: https://draculatheme.com
- Catppuccin: https://github.com/catppuccin/catppuccin
