package omnitunnel

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"tailscale.com/ipn"
)

// versionPage serves a Headscale-shaped /version page with the given version.
func versionPage(v string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/version" {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"version":"` + v + `","commit":"0123abc","buildTime":"2026-11-26T15:59:10Z",` +
			`"go":{"version":"go1.27.3","os":"linux","arch":"amd64"},"dirty":false}`))
	}
}

func adviceFrom(t *testing.T, h http.Handler) string {
	t.Helper()
	srv := httptest.NewServer(h)
	defer srv.Close()
	return headscaleAdvice(context.Background(), srv.URL, controlCheckClient())
}

func TestHeadscaleAdviceForOldVersionsOnly(t *testing.T) {
	for _, v := range []string{"v0.27.1+dirty", "0.27.1", "v0.29.7", "0.28.0-beta.2", "v0.9.9"} {
		got := adviceFrom(t, versionPage(v))
		release, _ := releaseVersion(v)
		shown := fmt.Sprintf("%d.%d.%d", release[0], release[1], release[2])
		// The whole note, pinned: it names the server's release and nothing the app's own build
		// reports (whose version reads "1.104.7-ERR-BuildInfo" in the app, 2026-12-08).
		want := "This Headscale server is version " + shown + ". Before 0.29.8, Headscale tells each device the " +
			"wrong Tailscale version for the others, so devices on Tailscale 1.106 or newer and devices on " +
			"older versions cannot reach each other through it. Update Headscale to 0.29.8 or newer."
		if got != want {
			t.Errorf("%s:\n got %q\nwant %q", v, got, want)
		}
	}
	for _, v := range []string{"v0.29.8", "0.29.8-beta.1", "v0.29.9", "0.30.0", "v1.0.0", "dev", "", "0.29", "v0.x.1"} {
		if got := adviceFrom(t, versionPage(v)); got != "" {
			t.Errorf("%s: want no note, got %q", v, got)
		}
	}
}

func TestHeadscaleAdviceIsSilentForOtherServers(t *testing.T) {
	cases := map[string]http.HandlerFunc{
		"not found": http.NotFound,
		"html": func(w http.ResponseWriter, r *http.Request) {
			_, _ = w.Write([]byte("<html><body>version 0.27.1</body></html>"))
		},
		"bad json": func(w http.ResponseWriter, r *http.Request) { _, _ = w.Write([]byte(`{"version":"v0.27.1"`)) },
		"not headscale's page": func(w http.ResponseWriter, r *http.Request) {
			_, _ = w.Write([]byte(`{"version":"v0.17.0","revision":"abc"}`))
		},
		"server error": func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(http.StatusInternalServerError)
			versionPage("v0.27.1")(w, r)
		},
		"too long": func(w http.ResponseWriter, r *http.Request) {
			_, _ = w.Write([]byte(`{"pad":"` + strings.Repeat("x", 8192) + `","version":"v0.27.1","commit":"a","go":{}}`))
		},
	}
	for name, h := range cases {
		if got := adviceFrom(t, h); got != "" {
			t.Errorf("%s: want no note, got %q", name, got)
		}
	}
}

func TestHeadscaleAdviceGivesUpInTime(t *testing.T) {
	release := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		select {
		case <-release:
		case <-r.Context().Done():
		}
		versionPage("v0.27.1")(w, r)
	}))
	defer srv.Close()
	defer close(release)
	ctx, cancel := context.WithTimeout(context.Background(), 200*time.Millisecond)
	defer cancel()
	start := time.Now()
	if got := headscaleAdvice(ctx, srv.URL, controlCheckClient()); got != "" {
		t.Errorf("want no note from a server that does not answer, got %q", got)
	}
	if took := time.Since(start); took > 3*time.Second {
		t.Errorf("the check waited %v", took)
	}
}

func TestHeadscaleAdviceFollowsRedirectsOnlyOnTheSameHost(t *testing.T) {
	old := httptest.NewServer(versionPage("v0.27.1"))
	defer old.Close()
	moved := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, old.URL+"/version", http.StatusFound)
	}))
	defer moved.Close()
	// Both listen on 127.0.0.1: the same host, so the redirect is followed.
	if got := headscaleAdvice(context.Background(), moved.URL, controlCheckClient()); !strings.Contains(got, "0.27.1") {
		t.Errorf("same host: want the note, got %q", got)
	}
	elsewhere := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, strings.Replace(old.URL, "127.0.0.1", "localhost", 1)+"/version", http.StatusFound)
	}))
	defer elsewhere.Close()
	if got := headscaleAdvice(context.Background(), elsewhere.URL, controlCheckClient()); got != "" {
		t.Errorf("another host: want no note, got %q", got)
	}
}

type countingTransport struct{ calls atomic.Int32 }

func (c *countingTransport) RoundTrip(r *http.Request) (*http.Response, error) {
	c.calls.Add(1)
	return nil, http.ErrHandlerTimeout
}

func TestHeadscaleAdviceNeverAsksTailscale(t *testing.T) {
	counter := &countingTransport{}
	client := &http.Client{Transport: counter}
	for _, control := range []string{"", "https://controlplane.tailscale.com", "https://login.tailscale.com/",
		"https://TailScale.com", "not a url", "ftp://headscale.example.com"} {
		if got := headscaleAdvice(context.Background(), control, client); got != "" {
			t.Errorf("%q: want no note, got %q", control, got)
		}
	}
	if n := counter.calls.Load(); n != 0 {
		t.Errorf("Tailscale's own control server was asked %d times", n)
	}
	// The same client does ask another server (the counter is live).
	headscaleAdvice(context.Background(), "https://headscale.example.com", client)
	if n := counter.calls.Load(); n != 1 {
		t.Errorf("want one request to a Headscale, got %d", n)
	}
}

func TestCheckControlKeepsTheAdviceWhileRunning(t *testing.T) {
	srv := httptest.NewServer(versionPage("v0.27.1+dirty"))
	defer srv.Close()
	ts := &tailscale{changed: make(chan struct{}, 1), wake: make(chan struct{}, 1)}
	tun := newTunnel(ts)
	if got := tun.Advice(); got != "" {
		t.Fatalf("before the check: %q", got)
	}
	ts.checkControl(context.Background(), srv.URL, controlCheckClient())
	if got := tun.Advice(); !strings.Contains(got, "version 0.27.1.") {
		t.Fatalf("want the note, got %q", got)
	}
	select {
	case <-ts.changed:
	default:
		t.Error("the check did not wake the tunnel's watchers")
	}
	ts.mu.Lock()
	ts.setState(ipn.Running)
	ts.mu.Unlock()
	if got := tun.Advice(); got == "" {
		t.Error("running cleared the advice")
	}
	if got := tun.Problem(); got != "" {
		t.Errorf("the advice is not a problem: %q", got)
	}

	current := httptest.NewServer(versionPage("v0.29.8"))
	defer current.Close()
	fresh := &tailscale{changed: make(chan struct{}, 1), wake: make(chan struct{}, 1)}
	fresh.checkControl(context.Background(), current.URL, controlCheckClient())
	if got := newTunnel(fresh).Advice(); got != "" {
		t.Errorf("0.29.8: want no note, got %q", got)
	}
}
