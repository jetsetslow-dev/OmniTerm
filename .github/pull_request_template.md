## What changed

<!-- Describe user-visible behavior and why this approach was chosen. -->

## Risk and security

<!-- Note lifecycle/race, data migration, SSH/terminal parsing, secret, network, or compatibility risks. -->

## Vulnerability exceptions

<!-- "None", or each entry this change adds to or renews in .github/vulnerability-exceptions.toml:
its ID, why there is no usable fix, whether govulncheck says it is reachable, and its expiry. -->

## Verification

- [ ] Relevant unit/regression tests added or updated
- [ ] `./gradlew testOpenSourceDebugUnitTest testPlayStoreDebugUnitTest --no-daemon`
- [ ] `./gradlew assembleDebug --no-daemon`
- [ ] UI changes include screenshots or recordings
- [ ] Documentation/terminal compatibility updated when behavior changed
- [ ] No credentials, host data, terminal secrets, keystores, or service-account files included

## Release notes

<!-- One concise user-facing bullet, or "None". -->
