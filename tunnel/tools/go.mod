// Tools for checking tunnel/ that never ship in the app: govulncheck (golang.org/x/vuln, BSD-3-Clause),
// which scripts/check-go-vulnerabilities.py builds from here. A module of its own, so these tools'
// requirements stay out of the tunnel library's build, licences and advisories; Dependabot keeps it
// current (.github/dependabot.yml). tools.go makes it a direct requirement, which Dependabot updates.
module github.com/jetsetslow-dev/omniterm/tunnel/tools

go 1.27.4

require golang.org/x/vuln v1.10.0

require (
	golang.org/x/mod v0.43.0 // indirect
	golang.org/x/sync v0.25.0 // indirect
	golang.org/x/sys v0.50.0 // indirect
	golang.org/x/telemetry v0.0.0-20261116191925-e77a43154acb // indirect
	golang.org/x/tools v0.53.0 // indirect
)
