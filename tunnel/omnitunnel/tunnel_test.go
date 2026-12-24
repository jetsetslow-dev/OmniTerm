package omnitunnel

import (
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"runtime"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/crypto/curve25519"
	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

type keyPair struct{ private, public []byte }

func newKeys(t *testing.T) keyPair {
	priv := make([]byte, 32)
	if _, err := rand.Read(priv); err != nil {
		t.Fatal(err)
	}
	priv[0] &= 248
	priv[31] = (priv[31] & 127) | 64
	pub, err := curve25519.X25519(priv, curve25519.Basepoint)
	if err != nil {
		t.Fatal(err)
	}
	return keyPair{priv, pub}
}

func b64(b []byte) string { return base64.StdEncoding.EncodeToString(b) }

// peer is the far side: a WireGuard device on its own netstack at 10.77.0.1, listening on loopback
// UDP, with a TCP echo service on port 22 of its tunnel address and a refusing port 23.
type peer struct {
	dev  *device.Device
	port int
	keys keyPair
}

func startPeer(t *testing.T, client keyPair) *peer {
	t.Helper()
	keys := newKeys(t)
	udp, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	port := udp.LocalAddr().(*net.UDPAddr).Port
	udp.Close()
	tunDev, tnet, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.77.0.1")}, nil, 1420)
	if err != nil {
		t.Fatal(err)
	}
	dev := device.NewDevice(tunDev, conn.NewDefaultBind(), device.NewLogger(device.LogLevelSilent, ""))
	uapi := fmt.Sprintf("private_key=%s\nlisten_port=%d\npublic_key=%s\nallowed_ip=10.77.0.2/32\n",
		hex.EncodeToString(keys.private), port, hex.EncodeToString(client.public))
	if err := dev.IpcSet(uapi); err != nil {
		t.Fatal(err)
	}
	if err := dev.Up(); err != nil {
		t.Fatal(err)
	}
	ln, err := tnet.ListenTCPAddrPort(netip.MustParseAddrPort("10.77.0.1:22"))
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				io.Copy(c, c)
			}()
		}
	}()
	t.Cleanup(func() { ln.Close(); dev.Close() })
	return &peer{dev, port, keys}
}

func clientConf(client keyPair, p *peer, endpointHost string, extra string) string {
	return fmt.Sprintf("[Interface]\nPrivateKey = %s\nAddress = 10.77.0.2/32\n%s\n[Peer]\nPublicKey = %s\nEndpoint = %s:%d\nAllowedIPs = 10.77.0.0/24\nPersistentKeepalive = 1\n",
		b64(client.private), extra, b64(p.keys.public), endpointHost, p.port)
}

type fakeResolver map[string]string

func (r fakeResolver) Resolve(host string) (string, error) {
	if a, ok := r[host]; ok {
		return a, nil
	}
	return "", errors.New("NXDOMAIN")
}

func fileOf(t *testing.T, fd int) *os.File {
	t.Helper()
	if fd < 0 {
		t.Fatal("no descriptor")
	}
	return os.NewFile(uintptr(fd), "app-end")
}

func TestATunnelCarriesAConnectionBothWays(t *testing.T) {
	client := newKeys(t)
	p := startPeer(t, client)
	tun, err := StartWireGuard(clientConf(client, p, "peer.lab", ""), fakeResolver{"peer.lab": "::1,127.0.0.1", "box.lab": "10.77.0.1"})
	if err != nil {
		t.Fatal(err)
	}
	defer tun.Close()

	fd, err := tun.DialFd("box.lab", 22, 10_000)
	if err != nil {
		t.Fatal(err)
	}
	f := fileOf(t, fd)
	if _, err := f.Write([]byte("hello through the tunnel")); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, 64)
	f.SetReadDeadline(time.Now().Add(5 * time.Second))
	n, err := io.ReadAtLeast(f, buf, len("hello through the tunnel"))
	if err != nil || string(buf[:n]) != "hello through the tunnel" {
		t.Fatalf("echo: %q %v", buf[:n], err)
	}
	if tun.Connections() != 1 {
		t.Fatalf("connections %d", tun.Connections())
	}
	if tun.LastHandshake() == 0 || tun.BytesIn() == 0 || tun.BytesOut() == 0 {
		t.Fatal("a handshake and traffic are counted")
	}

	// A big transfer arrives whole and in order.
	big := make([]byte, 3<<20)
	rand.Read(big)
	go f.Write(big)
	got := make([]byte, len(big))
	f.SetReadDeadline(time.Now().Add(30 * time.Second))
	if _, err := io.ReadFull(f, got); err != nil || string(got) != string(big) {
		t.Fatalf("3 MiB echo: %v", err)
	}

	// The app closing its end ends the connection inside the tunnel too.
	f.Close()
	waitFor(t, func() bool { return tun.Connections() == 0 })
}

func TestWhatTheTunnelCannotReachIsRefusedClearly(t *testing.T) {
	client := newKeys(t)
	p := startPeer(t, client)
	tun, err := StartWireGuard(clientConf(client, p, "127.0.0.1", ""), fakeResolver{})
	if err != nil {
		t.Fatal(err)
	}
	defer tun.Close()
	if _, err := tun.DialFd("192.168.1.10", 22, 2_000); err == nil || !strings.Contains(err.Error(), "outside this tunnel's AllowedIPs") {
		t.Fatalf("outside: %v", err)
	}
	if _, err := tun.DialFd("nowhere.lab", 22, 2_000); err == nil || !strings.Contains(err.Error(), "could not be found") {
		t.Fatalf("unknown name: %v", err)
	}
	if _, err := tun.DialFd("10.77.0.1", 23, 5_000); err == nil || !strings.Contains(err.Error(), "refused") {
		t.Fatalf("closed port: %v", err)
	}
	if _, err := tun.DialFd("10.77.0.9", 22, 1_500); err == nil || !strings.Contains(err.Error(), "timeout") {
		t.Fatalf("no such host inside: %v", err)
	}
	if _, err := tun.DialFd("10.77.0.1", 0, 1_000); err == nil {
		t.Fatal("port 0")
	}
}

func TestClosingTheTunnelEndsItsConnections(t *testing.T) {
	client := newKeys(t)
	p := startPeer(t, client)
	tun, err := StartWireGuard(clientConf(client, p, "127.0.0.1", ""), nil)
	if err != nil {
		t.Fatal(err)
	}
	fd, err := tun.DialFd("10.77.0.1", 22, 10_000)
	if err != nil {
		t.Fatal(err)
	}
	f := fileOf(t, fd)
	defer f.Close()
	tun.Close()
	f.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, err := f.Read(make([]byte, 1)); err != io.EOF {
		t.Fatalf("the app reads the end of the stream, got %v", err)
	}
	if _, err := tun.DialFd("10.77.0.1", 22, 1_000); err == nil || !strings.Contains(err.Error(), "closed") {
		t.Fatalf("after close: %v", err)
	}
	tun.Close() // twice is harmless
}

func TestAWrongPeerKeyNeverConnects(t *testing.T) {
	client := newKeys(t)
	p := startPeer(t, client)
	p.keys = newKeys(t) // the client trusts a key the peer does not have
	tun, err := StartWireGuard(clientConf(client, p, "127.0.0.1", ""), nil)
	if err != nil {
		t.Fatal(err)
	}
	defer tun.Close()
	if _, err := tun.DialFd("10.77.0.1", 22, 2_000); err == nil {
		t.Fatal("connected without a handshake")
	}
	if tun.LastHandshake() != 0 {
		t.Fatal("no handshake")
	}
}

// blockingResolver never answers until released: the phone's DNS on a dead network.
type blockingResolver struct{ release chan struct{} }

func (r blockingResolver) Resolve(host string) (string, error) {
	<-r.release
	return "127.0.0.1", nil
}

func TestAResolverThatNeverAnswersStopsTheDialLookup(t *testing.T) {
	release := make(chan struct{})
	defer close(release)
	w := &wireGuard{resolver: blockingResolver{release}}
	ctx, cancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
	defer cancel()
	start := time.Now()
	_, err := w.lookup(ctx, "box.lab")
	if err == nil || !strings.Contains(err.Error(), "box.lab could not be found") {
		t.Fatalf("lookup: %v", err)
	}
	if time.Since(start) > 5*time.Second {
		t.Fatalf("lookup waited %v for a resolver that never answered", time.Since(start))
	}
}

func TestAResolverThatNeverAnswersStopsTheStart(t *testing.T) {
	old := wireGuardResolveTimeout
	wireGuardResolveTimeout = 100 * time.Millisecond
	defer func() { wireGuardResolveTimeout = old }()
	release := make(chan struct{})
	defer close(release)
	client := newKeys(t)
	p := startPeer(t, client)
	start := time.Now()
	_, err := StartWireGuard(clientConf(client, p, "peer.lab", ""), blockingResolver{release})
	if err == nil || !strings.Contains(err.Error(), "peer.lab could not be found") {
		t.Fatalf("start: %v", err)
	}
	if time.Since(start) > 5*time.Second {
		t.Fatalf("start waited %v for a resolver that never answered", time.Since(start))
	}
}

func TestAnEndpointThatCannotBeFoundStopsTheStart(t *testing.T) {
	client := newKeys(t)
	p := startPeer(t, client)
	_, err := StartWireGuard(clientConf(client, p, "gone.example", ""), fakeResolver{})
	if err == nil || !strings.Contains(err.Error(), "gone.example could not be found") {
		t.Fatalf("got %v", err)
	}
}

func TestWireGuardEndpointFollowsNetworkChanges(t *testing.T) {
	client := newKeys(t)
	p := startPeer(t, client)
	resolver := &changingResolver{answer: "127.0.0.2"}
	conf := strings.Replace(clientConf(client, p, "peer.lab", ""), "PersistentKeepalive = 1\n", "", 1)
	tun, err := StartWireGuard(conf, resolver)
	if err != nil {
		t.Fatal(err)
	}
	defer tun.Close()
	w := tun.carrier.(*wireGuard)
	dev := w.dev
	before, err := dev.IpcGet()
	if err != nil {
		t.Fatal(err)
	}
	if want := fmt.Sprintf("endpoint=127.0.0.2:%d\n", p.port); !strings.Contains(before, want) {
		t.Fatal("the first resolved endpoint is missing")
	}

	resolver.set("127.0.0.1")
	NetworkChanged("wlan1")
	want := fmt.Sprintf("endpoint=127.0.0.1:%d\n", p.port)
	waitFor(t, func() bool {
		current, err := w.dev.IpcGet()
		return err == nil && strings.Contains(current, want)
	})
	if w.dev != dev || tun.State() != StateRunning {
		t.Fatal("the running WireGuard device was replaced")
	}
	fd, err := tun.DialFd("10.77.0.1", 22, 10_000)
	if err != nil {
		t.Fatalf("the new endpoint did not carry a connection: %v", err)
	}
	fileOf(t, fd).Close()
}

func waitFor(t *testing.T, ok func() bool) {
	t.Helper()
	for i := 0; i < 100; i++ {
		if ok() {
			return
		}
		time.Sleep(50 * time.Millisecond)
	}
	t.Fatal("timed out")
}

func requireProcessSurvives(t *testing.T) {
	t.Helper()
	if os.Getenv("OMNITUNNEL_RECOVERY_TEST") == "1" {
		return
	}
	cmd := exec.Command(os.Args[0], "-test.run=^"+t.Name()+"$")
	cmd.Env = append(os.Environ(), "OMNITUNNEL_RECOVERY_TEST=1")
	output, err := cmd.CombinedOutput()
	if err != nil {
		t.Fatalf("the panic killed the test process: %v\n%s", err, output)
	}
}

type panicResolver struct{}

func (panicResolver) Resolve(string) (string, error) { panic("private resolver panic") }

func TestAResolverPanicFailsTheTunnelWithoutCrashing(t *testing.T) {
	requireProcessSurvives(t)
	client := newKeys(t)
	p := startPeer(t, client)
	tun, err := StartWireGuard(clientConf(client, p, "127.0.0.1", ""), panicResolver{})
	if err != nil {
		t.Fatal(err)
	}
	defer tun.Close()
	fd, err := tun.DialFd("box.lab", 22, 1_000)
	if err == nil {
		if fd >= 0 {
			_ = fileOf(t, fd).Close()
		}
		t.Fatal("a panicking resolver connected")
	}
	if got := tun.State(); got != StateFailed {
		t.Fatalf("state after resolver panic: %q", got)
	}
	if got := tun.Problem(); got != "The tunnel stopped after an internal failure. Reconnect it." || strings.Contains(got, "private resolver panic") {
		t.Fatalf("problem after resolver panic: %q", got)
	}
	if got := tun.Connections(); got != 0 {
		t.Fatalf("connections after resolver panic: %d", got)
	}
}

// firstAnswerResolver answers the start's lookup and panics on every later one.
type firstAnswerResolver struct{ asked atomic.Bool }

func (r *firstAnswerResolver) Resolve(string) (string, error) {
	if r.asked.Swap(true) {
		panic("private resolver panic")
	}
	return "127.0.0.1", nil
}

func TestAResolverPanicOnANetworkChangeFailsTheTunnelWithoutCrashing(t *testing.T) {
	requireProcessSurvives(t)
	client := newKeys(t)
	p := startPeer(t, client)
	tun, err := StartWireGuard(clientConf(client, p, "peer.lab", ""), &firstAnswerResolver{})
	if err != nil {
		t.Fatal(err)
	}
	defer tun.Close()
	NetworkChanged("wlan1")
	waitFor(t, func() bool { return tun.State() == StateFailed })
}

type recoveryCarrier struct{ closed chan struct{} }

func (*recoveryCarrier) dial(context.Context, string, int, time.Time) (net.Conn, error) {
	return nil, io.EOF
}
func (*recoveryCarrier) hasDNS() bool         { return false }
func (*recoveryCarrier) lastHandshake() int64 { return 0 }
func (*recoveryCarrier) bytesIn() int64       { return 0 }
func (*recoveryCarrier) bytesOut() int64      { return 0 }
func (*recoveryCarrier) state() string        { return StateRunning }
func (*recoveryCarrier) authURL() string      { return "" }
func (*recoveryCarrier) problem() string      { return "" }
func (*recoveryCarrier) advice() string       { return "" }
func (*recoveryCarrier) addresses() string    { return "" }
func (c *recoveryCarrier) close()             { close(c.closed) }
func (*recoveryCarrier) setTunnel(*Tunnel)    {}

type panicConn struct {
	net.Conn
	closed chan struct{}
}

func (c *panicConn) Read([]byte) (int, error) { panic("private splice panic") }
func (c *panicConn) Close() error {
	close(c.closed)
	return c.Conn.Close()
}

func TestASplicePanicClosesPairsAndEndsBothCopiers(t *testing.T) {
	requireProcessSurvives(t)
	carrier := &recoveryCarrier{closed: make(chan struct{})}
	tun := newTunnel(carrier)
	defer tun.Close()
	before := runtime.NumGoroutine()
	inside, outside := net.Pipe()
	defer outside.Close()
	tcp := &panicConn{Conn: inside, closed: make(chan struct{})}
	fd, err := tun.join(tcp)
	if err != nil {
		t.Fatal(err)
	}
	f := fileOf(t, fd)
	defer f.Close()
	select {
	case <-tcp.closed:
	case <-time.After(5 * time.Second):
		t.Fatal("the panicking connection was not closed")
	}
	select {
	case <-carrier.closed:
	case <-time.After(5 * time.Second):
		t.Fatal("the panicking connection did not close its tunnel")
	}
	if got := tun.State(); got != StateFailed {
		t.Fatalf("state after splice panic: %q", got)
	}
	if got := tun.Problem(); got != "The tunnel stopped after an internal failure. Reconnect it." || strings.Contains(got, "private splice panic") {
		t.Fatalf("problem after splice panic: %q", got)
	}
	if got := tun.Connections(); got != 0 {
		t.Fatalf("connections after splice panic: %d", got)
	}
	f.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, err := f.Read(make([]byte, 1)); err == nil {
		t.Fatal("the app descriptor stayed open after the splice panic")
	}
	waitFor(t, func() bool { return runtime.NumGoroutine() <= before })
}

func TestJoinRejectsANonUnixConnection(t *testing.T) {
	requireProcessSurvives(t)
	fc, peer := net.Pipe()
	defer peer.Close()
	old := fileConn
	fileConn = func(*os.File) (net.Conn, error) { return fc, nil }
	defer func() { fileConn = old }()
	tun := newTunnel(&recoveryCarrier{closed: make(chan struct{})})
	fd, err := tun.join(nil)
	if fd != -1 || err == nil {
		t.Fatalf("join returned fd %d, error %v", fd, err)
	}
	peer.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, err := peer.Read(make([]byte, 1)); !errors.Is(err, io.EOF) {
		t.Fatalf("the rejected connection was not closed: %v", err)
	}
}
