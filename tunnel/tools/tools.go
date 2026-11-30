//go:build tools

// Package tools pins the tools in this module's go.mod; it is never built.
package tools

import _ "golang.org/x/vuln/cmd/govulncheck"
