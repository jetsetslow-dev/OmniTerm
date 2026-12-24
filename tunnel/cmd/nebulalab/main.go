// nebulalab is the repository's disposable Nebula lighthouse and SSH node. It uses the same
// pinned MIT userspace service as the phone; no kernel device, privileged container or host VPN.
// The node can also bridge other ports elsewhere (-forward), such as the shares fixture's.
package main

import (
	"crypto/ecdh"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	"github.com/slackhq/nebula"
	"github.com/slackhq/nebula/cert"
	"github.com/slackhq/nebula/config"
	"github.com/slackhq/nebula/logging"
	"github.com/slackhq/nebula/overlay"
	"github.com/slackhq/nebula/service"
)

func main() {
	state := flag.String("state", "/state", "private generated configuration folder")
	generate := flag.Bool("generate", false, "generate a fresh fixture identity set and exit")
	endpoint := flag.String("endpoint", "10.0.2.2:4242", "lighthouse's address as reached by the emulator")
	target := flag.String("target", "internal-a:2222", "repository SSH fixture reached by the Nebula node")
	var extra forwards
	flag.Var(&extra, "forward", "another node port bridged elsewhere: PORT=HOST:PORT, or FIRST-LAST=HOST port for port (repeatable)")
	flag.Parse()
	if *generate {
		if err := generateConfigs(*state, *endpoint); err != nil {
			fmt.Fprintln(os.Stderr, "Could not generate the Nebula fixture:", err)
			os.Exit(1)
		}
		return
	}
	lighthouse, err := start(filepath.Join(*state, "lighthouse.json"))
	if err != nil {
		fmt.Fprintln(os.Stderr, "Could not start the fixture lighthouse")
		os.Exit(1)
	}
	defer stop(lighthouse)
	node, err := start(filepath.Join(*state, "node.json"))
	if err != nil {
		fmt.Fprintln(os.Stderr, "Could not start the fixture node")
		os.Exit(1)
	}
	defer stop(node)
	bridges := map[int]string{22: *target}
	for _, value := range extra {
		ports, _ := parseForward(value) // checked as the flag was parsed
		for port, to := range ports {
			bridges[port] = to
		}
	}
	for port, to := range bridges {
		listener, err := node.Listen("tcp4", ":"+strconv.Itoa(port))
		if err != nil {
			fmt.Fprintln(os.Stderr, "Could not listen inside the fixture Nebula network")
			os.Exit(1)
		}
		defer listener.Close()
		go serve(listener, to)
	}
	fmt.Printf("Nebula fixture ready: lighthouse 10.88.0.1, SSH node 10.88.0.3:22, %d more port(s) forwarded\n", len(bridges)-1)
	signals := make(chan os.Signal, 1)
	signal.Notify(signals, syscall.SIGINT, syscall.SIGTERM)
	<-signals
}

func stop(s *service.Service) { _ = s.Close(); _ = s.Wait() }

// forwards holds the -forward flags, each checked as it is given.
type forwards []string

func (f *forwards) String() string { return strings.Join(*f, " ") }

func (f *forwards) Set(value string) error {
	if _, err := parseForward(value); err != nil {
		return err
	}
	*f = append(*f, value)
	return nil
}

// parseForward maps each node port of a -forward value to the address it is bridged to:
// PORT=HOST:PORT for one port, or FIRST-LAST=HOST for a range forwarded port for port (an FTP
// server's passive ports, say).
func parseForward(value string) (map[int]string, error) {
	ports, to, ok := strings.Cut(value, "=")
	if !ok || to == "" {
		return nil, fmt.Errorf("-forward %q: want PORT=HOST:PORT or FIRST-LAST=HOST", value)
	}
	first, last, isRange := strings.Cut(ports, "-")
	from, err := strconv.Atoi(first)
	if err != nil {
		return nil, fmt.Errorf("-forward %q: %q is not a port", value, first)
	}
	until := from
	if isRange {
		if until, err = strconv.Atoi(last); err != nil {
			return nil, fmt.Errorf("-forward %q: %q is not a port", value, last)
		}
	}
	if from < 1 || until > 65535 || until < from {
		return nil, fmt.Errorf("-forward %q: ports must be 1-65535, the first no higher than the last", value)
	}
	_, _, splitErr := net.SplitHostPort(to)
	if isRange && splitErr == nil {
		return nil, fmt.Errorf("-forward %q: a range forwards port for port, so name only the host", value)
	}
	if !isRange && splitErr != nil {
		return nil, fmt.Errorf("-forward %q: want HOST:PORT after =", value)
	}
	bridged := make(map[int]string, until-from+1)
	for port := from; port <= until; port++ {
		if isRange {
			bridged[port] = net.JoinHostPort(to, strconv.Itoa(port))
		} else {
			bridged[port] = to
		}
	}
	return bridged, nil
}

// serve bridges each connection [listener] accepts inside the Nebula network to [target].
func serve(listener net.Listener, target string) {
	for {
		conn, err := listener.Accept()
		if err != nil {
			return
		}
		go bridge(conn, target)
	}
}

// inboundPorts are the TCP ports the fixture's identities accept inside the Nebula network: the
// node's SSH and the shares fixture's SMB, FTP (and its passive range) and WebDAV, as forwarded by
// docker-compose.yml.
var inboundPorts = []string{"22", "21", "445", "8080", "21100-21110"}

func start(path string) (*service.Service, error) {
	c := config.NewC(logging.NewLogger(io.Discard))
	if err := c.Load(path); err != nil {
		return nil, err
	}
	control, err := nebula.Main(c, false, "OmniTerm fixture", logging.NewLogger(io.Discard), overlay.NewUserDeviceFromConfig)
	if err != nil {
		return nil, err
	}
	s, err := service.New(control)
	if err != nil {
		control.Stop()
	}
	return s, err
}

func bridge(inside net.Conn, target string) {
	defer inside.Close()
	outside, err := net.DialTimeout("tcp", target, 5*time.Second)
	if err != nil {
		return
	}
	defer outside.Close()
	finished := make(chan struct{})
	go func() { _, _ = io.Copy(inside, outside); _ = inside.Close(); close(finished) }()
	_, _ = io.Copy(outside, inside)
	_ = outside.Close()
	<-finished
}

func generateConfigs(dir, endpoint string) error {
	if _, err := netip.ParseAddrPort(endpoint); err != nil {
		return fmt.Errorf("endpoint must be IP:port")
	}
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	pub, caKey, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		return err
	}
	now := time.Now().Add(-time.Minute)
	ca, err := (&cert.TBSCertificate{
		Version: cert.Version2, Curve: cert.Curve_CURVE25519, Name: "OmniTerm disposable lab CA",
		IsCA: true, PublicKey: pub, NotBefore: now, NotAfter: now.Add(24 * time.Hour),
	}).Sign(nil, cert.Curve_CURVE25519, caKey)
	if err != nil {
		return err
	}
	caPEM, err := ca.MarshalPEM()
	if err != nil {
		return err
	}
	for i, name := range []string{"lighthouse", "phone", "node"} {
		key, err := ecdh.X25519().GenerateKey(rand.Reader)
		if err != nil {
			return err
		}
		identity, err := (&cert.TBSCertificate{
			Version: cert.Version2, Curve: cert.Curve_CURVE25519, Name: name,
			PublicKey: key.PublicKey().Bytes(), Networks: []netip.Prefix{netip.MustParsePrefix(fmt.Sprintf("10.88.0.%d/24", i+1))},
			NotBefore: now, NotAfter: now.Add(23 * time.Hour),
		}).Sign(ca, cert.Curve_CURVE25519, caKey)
		if err != nil {
			return err
		}
		identityPEM, err := identity.MarshalPEM()
		if err != nil {
			return err
		}
		underlay := "127.0.0.1:4242"
		if name == "phone" {
			underlay = endpoint
		}
		settings := map[string]any{
			"pki":             map[string]string{"ca": string(caPEM), "cert": string(identityPEM), "key": string(cert.MarshalPrivateKeyToPEM(cert.Curve_CURVE25519, key.Bytes()))},
			"static_host_map": map[string][]string{"10.88.0.1": {underlay}},
			"lighthouse":      map[string]any{"hosts": []string{"10.88.0.1"}, "interval": 1},
			"listen":          map[string]any{"host": "0.0.0.0", "port": 0},
			"firewall": map[string]any{
				"inbound":  inboundRules(),
				"outbound": []map[string]string{{"proto": "any", "port": "any", "host": "any"}},
			},
		}
		if name == "lighthouse" {
			settings["lighthouse"] = map[string]any{"am_lighthouse": true}
			settings["listen"] = map[string]any{"host": "0.0.0.0", "port": 4242}
			settings["static_host_map"] = map[string]any{}
		}
		// JSON is YAML too, and escaping the inline PEMs this way cannot corrupt indentation.
		raw, err := json.MarshalIndent(settings, "", "  ")
		if err != nil {
			return err
		}
		path := filepath.Join(dir, name+".json")
		if err := os.WriteFile(path, raw, 0600); err != nil {
			return err
		}
		// WriteFile's perm applies only on creation; an existing loose file stays loose.
		if err := os.Chmod(path, 0600); err != nil {
			return err
		}
	}
	return nil
}

func inboundRules() []map[string]string {
	rules := make([]map[string]string, 0, len(inboundPorts))
	for _, port := range inboundPorts {
		rules = append(rules, map[string]string{"proto": "tcp", "port": port, "host": "any"})
	}
	return rules
}
