// Package omnitunnel carries OmniTerm's connections to a host through a tunnel the user set up for
// it, entirely inside the app: a WireGuard tunnel or a Tailscale (or Headscale) node, each on
// gVisor's netstack, so the phone's system VPN slot is never used and nothing else on the phone
// goes through it.
//
// Kotlin asks a running [Tunnel] to dial a host and gets back one end of a private socket pair; the
// other end is joined to the TCP connection inside the tunnel. Nothing listens on any port.
package omnitunnel

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

// Resolver looks a host name up with the phone's own DNS, for names the tunnel has no DNS server
// for (a peer's Endpoint, or every name when the configuration sets no DNS). It returns the
// addresses joined by commas.
type Resolver interface {
	Resolve(host string) (string, error)
}

// Tunnel is one running tunnel, of any kind: what reaches the hosts is its carrier, and what is
// common to every kind (the connections handed to the app, Close) is here.
type Tunnel struct {
	carrier carrier

	mu      sync.Mutex
	closed  bool
	failure string
	pairs   map[*pair]struct{}
}

// carrier is what one kind of tunnel does: WireGuard's device, or a Tailscale node.
type carrier interface {
	// dial connects to host:port inside the tunnel before deadline, and never anywhere else.
	dial(ctx context.Context, host string, port int, deadline time.Time) (net.Conn, error)
	hasDNS() bool
	lastHandshake() int64
	bytesIn() int64
	bytesOut() int64
	state() string
	authURL() string
	problem() string
	// advice is what the user should know about the tunnel that is no failure, kept while it runs.
	advice() string
	addresses() string
	close()
	setTunnel(*Tunnel)
}

// The states a tunnel reports (State): only a running one carries connections.
const (
	StateRunning       = "running"
	StateStarting      = "starting"
	StateNeedsLogin    = "needs-login"
	StateNeedsApproval = "needs-approval"
	StateFailed        = "failed"
)

type tunnelRef struct{ tunnel *Tunnel }

func (r *tunnelRef) setTunnel(t *Tunnel) { r.tunnel = t }

func newTunnel(c carrier) *Tunnel {
	t := &Tunnel{carrier: c, pairs: map[*pair]struct{}{}}
	c.setTunnel(t)
	return t
}

func goRecovered(body func(), onPanic func()) {
	go func() {
		defer func() {
			if recover() != nil {
				onPanic()
			}
		}()
		body()
	}()
}

func (t *Tunnel) fail() {
	t.mu.Lock()
	t.failure = "The tunnel stopped after an internal failure. Reconnect it."
	t.mu.Unlock()
	t.Close()
}

// CheckWireGuard says what is wrong with a wg-quick configuration, or "" when it can be used.
func CheckWireGuard(conf string) string {
	if _, err := parseWireGuard(conf); err != nil {
		return err.Error()
	}
	return ""
}

// wireGuard carries a tunnel over WireGuard on its own netstack.
type wireGuard struct {
	tunnelRef
	dev      *device.Device
	tnet     *netstack.Net
	allowed  []netip.Prefix
	dns      bool
	peers    []wireGuardPeer
	resolver Resolver
	addrs    string

	lookups atomic.Int64 // the newest network-change lookup; an older result is dropped
	mu      sync.Mutex   // guards closed, and serializes endpoint updates with close
	closed  bool
}

var wireGuardNodes sync.Map // *wireGuard -> struct{}; only NetworkChanged walks it, no poller

// wireGuardResolveTimeout bounds each start or network-change resolution pass across all peers:
// the phone's resolver can block indefinitely on a dead network, and tunnel work must not.
var wireGuardResolveTimeout = 15 * time.Second

// StartWireGuard brings a WireGuard tunnel up from a wg-quick configuration.
func StartWireGuard(conf string, resolver Resolver) (*Tunnel, error) {
	c, err := parseWireGuard(conf)
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithTimeout(context.Background(), wireGuardResolveTimeout)
	defer cancel()
	endpoints := make([]string, len(c.peers))
	for i, p := range c.peers {
		endpoints[i], err = resolveEndpoint(ctx, p.endpoint, resolver, nil)
		if err != nil {
			return nil, err
		}
	}
	tunDev, tnet, err := netstack.CreateNetTUN(c.addresses, c.dns, c.mtu)
	if err != nil {
		return nil, fmt.Errorf("The tunnel could not be set up: %v", err)
	}
	dev := device.NewDevice(tunDev, conn.NewDefaultBind(), device.NewLogger(device.LogLevelSilent, ""))
	if err := dev.IpcSet(c.uapi(endpoints)); err != nil {
		dev.Close()
		return nil, errors.New("WireGuard refused the configuration.")
	}
	if err := dev.Up(); err != nil {
		dev.Close()
		return nil, fmt.Errorf("The tunnel could not start: %v", err)
	}
	var addrs []string
	for _, a := range c.addresses {
		addrs = append(addrs, a.String())
	}
	w := &wireGuard{
		dev:      dev,
		tnet:     tnet,
		allowed:  c.allowedPrefixes(),
		dns:      len(c.dns) > 0,
		peers:    c.peers,
		resolver: resolver,
		addrs:    strings.Join(addrs, ","),
	}
	tun := newTunnel(w) // before a network change can find w: its lookups report to the tunnel
	wireGuardNodes.Store(w, struct{}{})
	return tun, nil
}

// DialFd connects to host:port through the tunnel and returns the app's end of a socket pair
// joined to that connection. The caller owns the descriptor and closes it when done.
func (t *Tunnel) DialFd(host string, port int, timeoutMs int) (int, error) {
	if port < 1 || port > 65535 {
		return -1, errors.New("The port must be from 1 to 65535.")
	}
	if timeoutMs <= 0 {
		timeoutMs = 15_000
	}
	t.mu.Lock()
	closed := t.closed
	t.mu.Unlock()
	if closed {
		return -1, errors.New("The tunnel is closed.")
	}
	deadline := time.Now().Add(time.Duration(timeoutMs) * time.Millisecond)
	ctx, cancel := context.WithDeadline(context.Background(), deadline)
	defer cancel()
	tcp, err := t.carrier.dial(ctx, host, port, deadline)
	if err != nil {
		return -1, err
	}
	fd, err := t.join(tcp)
	if err != nil {
		tcp.Close()
		return -1, err
	}
	return fd, nil
}

func (w *wireGuard) dial(ctx context.Context, host string, port int, deadline time.Time) (net.Conn, error) {
	addrs, err := w.lookup(ctx, host)
	if err != nil {
		return nil, err
	}
	var inside []netip.Addr
	for _, a := range addrs {
		if w.routes(a) {
			inside = append(inside, a)
		}
	}
	if len(inside) == 0 {
		return nil, fmt.Errorf("%s is outside this tunnel's AllowedIPs.", host)
	}
	var lastErr error
	for i, a := range inside {
		left := time.Until(deadline)
		if left <= 0 {
			break
		}
		share := left / time.Duration(len(inside)-i)
		dctx, dcancel := context.WithTimeout(ctx, share)
		tcp, err := w.tnet.DialContextTCPAddrPort(dctx, netip.AddrPortFrom(a, uint16(port)))
		dcancel()
		if err != nil {
			lastErr = err
			continue
		}
		return tcp, nil
	}
	return nil, dialFailure(lastErr)
}

// dialFailure is what the app shows when no address answered: a timeout, or the refusal.
func dialFailure(lastErr error) error {
	if lastErr == nil || errors.Is(lastErr, context.DeadlineExceeded) || strings.Contains(lastErr.Error(), "timed out") {
		return errors.New("timeout: socket is not established")
	}
	return fmt.Errorf("Connection refused through the tunnel: %v", lastErr)
}

// HasDNS says whether the tunnel finds names itself: a WireGuard configuration's DNS servers, or
// Tailscale's MagicDNS.
func (t *Tunnel) HasDNS() bool { return t.carrier.hasDNS() }

// Connections is how many connections are open through the tunnel.
func (t *Tunnel) Connections() int {
	t.mu.Lock()
	defer t.mu.Unlock()
	return len(t.pairs)
}

// LastHandshake is when the newest handshake with any peer completed, in Unix seconds, or 0.
func (t *Tunnel) LastHandshake() int64 { return t.carrier.lastHandshake() }

// BytesIn is how much has come in from every peer.
func (t *Tunnel) BytesIn() int64 { return t.carrier.bytesIn() }

// BytesOut is how much has gone out to every peer.
func (t *Tunnel) BytesOut() int64 { return t.carrier.bytesOut() }

// State is one of the State constants: a WireGuard tunnel is running from the start, a Tailscale
// one once it has signed in.
func (t *Tunnel) State() string {
	t.mu.Lock()
	closed := t.closed
	t.mu.Unlock()
	if closed {
		return StateFailed
	}
	return t.carrier.state()
}

// AuthURL is the page where the user signs this tunnel in, while it needs that; else "".
func (t *Tunnel) AuthURL() string { return t.carrier.authURL() }

// Problem is why the tunnel is not running, in the user's words, or "".
func (t *Tunnel) Problem() string {
	t.mu.Lock()
	failure := t.failure
	t.mu.Unlock()
	if failure != "" {
		return failure
	}
	return t.carrier.problem()
}

// Advice is what the user should know about the tunnel that does not stop it (an old Headscale
// control server), in the user's words, or "". Unlike Problem, it stays while the tunnel runs.
func (t *Tunnel) Advice() string { return t.carrier.advice() }

// Addresses are the phone's own addresses inside the tunnel, joined by commas.
func (t *Tunnel) Addresses() string { return t.carrier.addresses() }

// Close takes the tunnel down and ends every connection through it.
func (t *Tunnel) Close() {
	t.mu.Lock()
	if t.closed {
		t.mu.Unlock()
		return
	}
	t.closed = true
	pairs := t.pairs
	t.pairs = map[*pair]struct{}{}
	t.mu.Unlock()
	for p := range pairs {
		p.close()
	}
	t.carrier.close()
}

func (w *wireGuard) hasDNS() bool      { return w.dns }
func (w *wireGuard) state() string     { return StateRunning }
func (w *wireGuard) authURL() string   { return "" }
func (w *wireGuard) problem() string   { return "" }
func (w *wireGuard) advice() string    { return "" }
func (w *wireGuard) bytesIn() int64    { return w.stat("rx_bytes", false) }
func (w *wireGuard) bytesOut() int64   { return w.stat("tx_bytes", false) }
func (w *wireGuard) addresses() string { return w.addrs }

func (w *wireGuard) close() {
	wireGuardNodes.Delete(w)
	w.mu.Lock()
	defer w.mu.Unlock()
	w.closed = true
	w.dev.Close()
}

func wireGuardNetworkChanged() {
	wireGuardNodes.Range(func(key, _ any) bool {
		w := key.(*wireGuard)
		goRecovered(w.resolveAgain, w.tunnel.fail)
		return true
	})
}

// resolveAgain gives each peer's newly resolved endpoint to the running device. A lookup that
// fails keeps that peer's last endpoint.
func (w *wireGuard) resolveAgain() {
	lookup := w.lookups.Add(1)
	ctx, cancel := context.WithTimeout(context.Background(), wireGuardResolveTimeout)
	defer cancel()
	endpoints := make([]string, len(w.peers))
	for i, p := range w.peers {
		endpoint, err := resolveEndpoint(ctx, p.endpoint, w.resolver, w.tunnel)
		if err == nil {
			endpoints[i] = endpoint
		}
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.closed || lookup != w.lookups.Load() {
		return
	}
	for i, p := range w.peers {
		if endpoints[i] == "" {
			continue
		}
		uapi := fmt.Sprintf("public_key=%s\nupdate_only=true\nendpoint=%s\n", p.publicKey, endpoints[i])
		_ = w.dev.IpcSet(uapi)
	}
}

func (w *wireGuard) lastHandshake() int64 { return w.stat("last_handshake_time_sec", true) }

func (w *wireGuard) routes(a netip.Addr) bool {
	for _, p := range w.allowed {
		if p.Contains(a.Unmap()) {
			return true
		}
	}
	return false
}

func (w *wireGuard) lookup(ctx context.Context, host string) ([]netip.Addr, error) {
	host = strings.TrimSuffix(strings.TrimPrefix(host, "["), "]")
	if a, err := netip.ParseAddr(host); err == nil {
		return []netip.Addr{a.Unmap()}, nil
	}
	if w.dns {
		names, err := w.tnet.LookupContextHost(ctx, host)
		if err != nil || len(names) == 0 {
			return nil, fmt.Errorf("%s could not be found through the tunnel's DNS.", host)
		}
		return parseAddrs(names), nil
	}
	if w.resolver == nil {
		return nil, fmt.Errorf("%s could not be found.", host)
	}
	text, err := resolveText(ctx, host, w.resolver, w.tunnel)
	if err != nil {
		if errors.Is(err, context.DeadlineExceeded) || errors.Is(err, context.Canceled) {
			return nil, fmt.Errorf("%s could not be found within the time allowed.", host)
		}
		return nil, fmt.Errorf("%s could not be found.", host)
	}
	addrs := parseAddrs(strings.Split(text, ","))
	if len(addrs) == 0 {
		return nil, fmt.Errorf("%s could not be found.", host)
	}
	return addrs, nil
}

// isHostName says whether s is a DNS name with at least two labels, such as ssh.example.com, and
// no IP address, URL, port or path: the only names the phone ever looks up for a tunnel. An
// underscore is allowed: DNS, Cloudflare and certificates carry names such as my_server.example.com.
func isHostName(s string) bool {
	if len(s) > 253 || !strings.Contains(s, ".") || net.ParseIP(s) != nil {
		return false
	}
	for _, label := range strings.Split(s, ".") {
		if len(label) == 0 || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
			return false
		}
		for _, ch := range label {
			if !(ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z' || ch >= '0' && ch <= '9' || ch == '-' || ch == '_') {
				return false
			}
		}
	}
	return true
}

// resolveText is resolver's answer for host, abandoning the wait when ctx ends. The resolver
// itself (the phone's DNS over gomobile) cannot be cancelled, so it runs in a goroutine whose
// result nobody reads after a deadline; the buffered channel keeps that goroutine from blocking.
func resolveText(ctx context.Context, host string, resolver Resolver, tun *Tunnel) (string, error) {
	// A pass whose budget is spent asks the phone's DNS nothing more: each ask is a lookup, and a
	// goroutine, that nobody would read.
	if err := ctx.Err(); err != nil {
		return "", err
	}
	type result struct {
		text string
		err  error
	}
	done := make(chan result, 1)
	goRecovered(func() {
		text, err := resolver.Resolve(host)
		done <- result{text, err}
	}, func() {
		if tun != nil {
			tun.fail()
		}
		done <- result{err: errors.New("name resolution stopped")}
	})
	select {
	case <-ctx.Done():
		return "", ctx.Err()
	case r := <-done:
		return r.text, r.err
	}
}

func resolveEndpoint(ctx context.Context, endpoint string, resolver Resolver, tun *Tunnel) (string, error) {
	if endpoint == "" {
		return "", nil
	}
	host, port, _ := splitEndpoint(endpoint)
	addr, err := resolveOneCtx(ctx, host, resolver, tun)
	if err != nil {
		return "", fmt.Errorf("The peer's Endpoint %s could not be found.", host)
	}
	return netip.AddrPortFrom(addr, uint16(port)).String(), nil
}

// resolveOneCtx is host's address: host itself when it is one, else the phone's own DNS's answer
// through resolver, an IPv4 address first. Never the tunnel's DNS or Go's own resolver.
func resolveOneCtx(ctx context.Context, host string, resolver Resolver, tun *Tunnel) (netip.Addr, error) {
	if a, err := netip.ParseAddr(host); err == nil {
		return a.Unmap(), nil
	}
	if resolver == nil {
		return netip.Addr{}, errors.New("no resolver")
	}
	text, err := resolveText(ctx, host, resolver, tun)
	if err != nil {
		return netip.Addr{}, err
	}
	addrs := parseAddrs(strings.Split(text, ","))
	if len(addrs) == 0 {
		return netip.Addr{}, errors.New("no address")
	}
	// An IPv4 address first: a phone on IPv4-only mobile data cannot reach a v6 endpoint.
	for _, a := range addrs {
		if a.Is4() {
			return a, nil
		}
	}
	return addrs[0], nil
}

func parseAddrs(items []string) []netip.Addr {
	var out []netip.Addr
	for _, item := range items {
		if a, err := netip.ParseAddr(strings.TrimSpace(item)); err == nil {
			out = append(out, a.Unmap())
		}
	}
	return out
}

func (w *wireGuard) stat(key string, newest bool) int64 {
	text, err := w.dev.IpcGet()
	if err != nil {
		return 0
	}
	var total int64
	for _, line := range strings.Split(text, "\n") {
		k, v, ok := strings.Cut(line, "=")
		if !ok || k != key {
			continue
		}
		n, err := strconv.ParseInt(v, 10, 64)
		if err != nil {
			continue
		}
		if newest {
			total = max(total, n)
		} else {
			total += n
		}
	}
	return total
}

// pair is one connection: the Go end of the socket pair and the TCP connection in the tunnel.
type pair struct {
	app  *net.UnixConn
	tcp  net.Conn
	once sync.Once
}

func (p *pair) close() {
	p.once.Do(func() {
		p.app.Close()
		p.tcp.Close()
	})
}

var fileConn = net.FileConn

func (t *Tunnel) join(tcp net.Conn) (int, error) {
	fds, err := socketPair()
	if err != nil {
		return -1, fmt.Errorf("The connection could not be handed to the app: %v", err)
	}
	file := os.NewFile(uintptr(fds[0]), "omnitunnel")
	fc, err := fileConn(file)
	file.Close()
	if err != nil {
		syscall.Close(fds[1])
		return -1, fmt.Errorf("The connection could not be handed to the app: %v", err)
	}
	app, ok := fc.(*net.UnixConn)
	if !ok {
		fc.Close()
		syscall.Close(fds[1])
		return -1, errors.New("The connection could not be handed to the app.")
	}
	p := &pair{app: app, tcp: tcp}
	t.mu.Lock()
	if t.closed {
		t.mu.Unlock()
		p.close()
		syscall.Close(fds[1])
		return -1, errors.New("The tunnel is closed.")
	}
	t.pairs[p] = struct{}{}
	t.mu.Unlock()
	goRecovered(func() { t.splice(p) }, t.fail)
	return fds[1], nil
}

// splice copies both ways. When the app closes its end the whole connection ends; when the host
// closes, the app reads the end of the stream and then closes its end.
func (t *Tunnel) splice(p *pair) {
	done := make(chan struct{})
	goRecovered(func() {
		defer close(done)
		copyAll(p.app, p.tcp)
		_ = p.app.CloseWrite()
	}, t.fail)
	copyAll(p.tcp, p.app)
	p.close()
	<-done
	t.mu.Lock()
	delete(t.pairs, p)
	t.mu.Unlock()
}

func copyAll(dst, src net.Conn) {
	buf := make([]byte, 32*1024)
	for {
		n, err := src.Read(buf)
		if n > 0 {
			if _, werr := dst.Write(buf[:n]); werr != nil {
				return
			}
		}
		if err != nil {
			return
		}
	}
}
