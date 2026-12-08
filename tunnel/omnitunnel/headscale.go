package omnitunnel

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// minHeadscale is the first Headscale that tells each device the other devices' own Tailscale
// capability version (https://github.com/juanfont/headscale/pull/3724). Before it, Headscale gives
// every peer the version of the device reading the map, so a device on Tailscale 1.106 or newer
// starts hybrid handshakes with peers on older versions, which drop them: the two cannot reach each
// other through that server.
var minHeadscale = [3]int{0, 29, 8}

// controlCheckTimeout bounds the one /version read; the tunnel never waits for it.
const controlCheckTimeout = 5 * time.Second

// headscaleAdvice reads the control server's public /version page once and, for a Headscale older
// than [minHeadscale], says what the user should know; else "". Tailscale's own control server is
// never asked. Every failure is silent (no page, not Headscale, no answer in time): it is a hint,
// and the tunnel does not depend on it.
func headscaleAdvice(ctx context.Context, control string, client *http.Client) string {
	u, err := url.Parse(control)
	if control == "" || err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		return ""
	}
	host := strings.ToLower(u.Hostname())
	if host == "tailscale.com" || strings.HasSuffix(host, ".tailscale.com") {
		return ""
	}
	ctx, cancel := context.WithTimeout(ctx, controlCheckTimeout)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, strings.TrimSuffix(control, "/")+"/version", nil)
	if err != nil {
		return ""
	}
	req.Header.Set("User-Agent", "OmniTerm")
	req.Header.Set("Accept", "application/json")
	resp, err := client.Do(req)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return ""
	}
	// Headscale's page: {"version":"v0.27.1+dirty","commit":"…","buildTime":"…","go":{…},"dirty":true}.
	var page struct {
		Version string          `json:"version"`
		Commit  string          `json:"commit"`
		Go      json.RawMessage `json:"go"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 4096)).Decode(&page); err != nil ||
		page.Commit == "" || len(page.Go) == 0 {
		return ""
	}
	got, ok := releaseVersion(page.Version)
	if !ok || !older(got, minHeadscale) {
		return ""
	}
	// Only the server's release is named: the app's own build reports its Tailscale version as
	// "1.104.7-ERR-BuildInfo" (no build information in a gomobile library).
	return fmt.Sprintf("This Headscale server is version %d.%d.%d. Before 0.29.8, Headscale tells each device the "+
		"wrong Tailscale version for the others, so devices on Tailscale 1.106 or newer and devices on "+
		"older versions cannot reach each other through it. Update Headscale to 0.29.8 or newer.",
		got[0], got[1], got[2])
}

// controlCheckClient asks the control server directly over the phone's network, as the node does:
// no proxy, no cookies, and a redirect followed only on the same host.
func controlCheckClient() *http.Client {
	transport := http.DefaultTransport.(*http.Transport).Clone()
	transport.Proxy = nil
	return &http.Client{
		Transport: transport,
		Timeout:   controlCheckTimeout,
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			if len(via) >= 3 || !strings.EqualFold(req.URL.Hostname(), via[0].URL.Hostname()) {
				return http.ErrUseLastResponse
			}
			return nil
		},
	}
}

// releaseVersion reads x.y.z from a version like "v0.27.1+dirty" or "0.30.0-beta.1".
func releaseVersion(text string) ([3]int, bool) {
	var out [3]int
	text = strings.TrimPrefix(strings.TrimSpace(text), "v")
	if i := strings.IndexAny(text, "+-"); i >= 0 {
		text = text[:i]
	}
	parts := strings.Split(text, ".")
	if len(parts) != 3 {
		return out, false
	}
	for i, p := range parts {
		n, err := strconv.Atoi(p)
		if err != nil || n < 0 {
			return out, false
		}
		out[i] = n
	}
	return out, true
}

func older(a, b [3]int) bool {
	for i := range a {
		if a[i] != b[i] {
			return a[i] < b[i]
		}
	}
	return false
}
