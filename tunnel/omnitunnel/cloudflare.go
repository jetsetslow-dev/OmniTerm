package omnitunnel

// Protocol reference only: cloudflare/cloudflared (Apache-2.0), carrier/websocket.go,
// cmd/cloudflared/access/carrier.go and websocket/connection.go. No upstream code copied.
import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/url"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"
)

type accessConfig struct {
	// The Access applications this service token was set up for: the first (the only one a config
	// written before there could be several has), then the others.
	Hostname     string   `json:"hostname"`
	More         []string `json:"hostnames"`
	ClientID     string   `json:"clientId"`
	ClientSecret string   `json:"clientSecret"`

	hosts []string // Hostname and More, checked; nothing else is ever dialled.
}

func parseAccess(text string) (*accessConfig, error) {
	var c accessConfig
	if json.Unmarshal([]byte(text), &c) != nil {
		return nil, errors.New("Enter the Cloudflare Access settings again.")
	}
	for _, name := range append([]string{c.Hostname}, c.More...) {
		name = accessHostname(name)
		if !isHostName(name) {
			return nil, errors.New(accessHostnameOnly)
		}
		if !slices.Contains(c.hosts, name) {
			c.hosts = append(c.hosts, name)
		}
	}
	for _, v := range []string{c.ClientID, c.ClientSecret} {
		if v == "" || len(v) > 4096 {
			return nil, errors.New("Enter both the service token's client ID and secret.")
		}
		for _, ch := range v {
			if ch < 33 || ch > 126 {
				return nil, errors.New("The service token must contain only visible characters without spaces.")
			}
		}
	}
	return &c, nil
}

// accessHostname is a hostname as it is compared.
func accessHostname(typed string) string { return strings.ToLower(strings.TrimSpace(typed)) }

// CheckCloudflareAccess validates locally; it never contacts Cloudflare.
func CheckCloudflareAccess(text string) string {
	_, err := parseAccess(text)
	if err != nil {
		return err.Error()
	}
	return ""
}

type cloudflareAccess struct {
	tunnelRef
	config *accessConfig
	client *http.Client
	payloadCounters
}

// accessHostnameOnly is the answer for anything that is not an Access application's hostname.
const accessHostnameOnly = "Enter each Access application's hostname only, such as ssh.example.com, without a URL, path or port."

// StartCloudflareAccess prepares an opt-in service-token carrier; only DialFd makes a request.
// One service token may be allowed on several Access applications, and the config lists their
// hostnames. The token goes to those and nowhere else: any other name (a host's own address, a
// typo, an imported host's) is refused here before any request, whatever the app asked for.
// Each request goes to that hostname over HTTPS port 443, path /, with public TLS verified before
// the token is sent and no redirect followed. The host's port is used for its
// direct Wi-Fi route only: Cloudflare's origin configuration selects the SSH destination.
// Arbitrary destinations/bastion mode, UDP and interactive login are unsupported.
func StartCloudflareAccess(text string) (*Tunnel, error) {
	c, err := parseAccess(text)
	if err != nil {
		return nil, err
	}
	transport := accessTransport()
	// Normal platform public roots and hostname verification. No user-configurable TLS bypass.
	return newTunnel(&cloudflareAccess{config: c, client: &http.Client{
		Transport:     transport,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}}), nil
}

func (a *cloudflareAccess) dial(ctx context.Context, host string, _ int, _ time.Time) (net.Conn, error) {
	host = accessHostname(host)
	if !slices.Contains(a.config.hosts, host) {
		return nil, errors.New("This Cloudflare Access tunnel reaches only the hostnames saved in it, so nothing was sent.")
	}
	headers := make(http.Header)
	headers.Set("CF-Access-Client-Id", a.config.ClientID)
	headers.Set("CF-Access-Client-Secret", a.config.ClientSecret)
	headers.Set("User-Agent", "OmniTerm")
	ws, resp, err := websocket.Dial(ctx, "https://"+host+"/", &websocket.DialOptions{
		HTTPClient: a.client, HTTPHeader: headers, CompressionMode: websocket.CompressionDisabled,
	})
	if err != nil {
		return nil, accessFailure(host, resp, err)
	}
	// Dial's deadline must not cancel a successfully opened stream when DialFd returns.
	stream := &accessStream{Conn: websocket.NetConn(context.Background(), ws, websocket.MessageBinary), done: make(chan struct{})}
	every := accessPingEvery
	goRecovered(func() { accessKeepAlive(ws, every, stream.done) }, a.tunnel.fail)
	return a.payloadCounters.wrap(stream), nil
}

// accessPingEvery is how often an open stream pings Cloudflare. Cloudflare closes a WebSocket
// that carries nothing for a while and asks clients for a ping/pong heartbeat
// (developers.cloudflare.com/network/websockets/), and a terminal left idle with SSH keep-alive
// off carries nothing. cloudflared's client side sends no pings (carrier/websocket.go); its
// origin side pings every 54 s (websocket/connection.go, defaultPingPeriod = defaultPongWait*9/10
// with defaultPongWait 60 s), and that period is used here.
var accessPingEvery = 54 * time.Second

// accessKeepAlive pings until done closes. A ping that gets no pong changes nothing: SSH's own
// keep-alive decides when a connection is dead. Pongs are read while the stream reads, which the
// tunnel's copy always is.
func accessKeepAlive(ws *websocket.Conn, every time.Duration, done <-chan struct{}) {
	tick := time.NewTicker(every)
	defer tick.Stop()
	for {
		select {
		case <-done:
			return
		case <-tick.C:
			ctx, cancel := context.WithTimeout(context.Background(), every)
			_ = ws.Ping(ctx)
			cancel()
		}
	}
}

// accessStream ends its pings when the connection is closed.
type accessStream struct {
	net.Conn
	once sync.Once
	done chan struct{}
}

func (s *accessStream) Close() error {
	s.once.Do(func() { close(s.done) })
	return s.Conn.Close()
}

// accessFailure says which part refused: the name, the certificate, the network, the token, the
// policy or the service behind Cloudflare. It names host (a saved hostname) and never returns
// server bodies, Location queries or the request's error: they may reflect either token.
func accessFailure(host string, resp *http.Response, err error) error {
	if resp == nil {
		return errors.New(accessUnreachable(host, err))
	}
	// Cloudflare answered: 502, 521-523 and 530 (error 1033) mean its tunnel or the SSH service
	// behind it is down, which the phone's connection cannot fix.
	if resp.StatusCode >= 500 {
		return errors.New("Cloudflare answered but could not reach the service behind " + host + ". Check that its Cloudflare Tunnel (cloudflared) is running and its SSH service is up.")
	}
	if resp.StatusCode == 429 {
		return errors.New("Cloudflare is limiting connections to " + host + ". Wait a minute and try again.")
	}
	// A denial cannot tell a wrong or expired token from a policy that does not include it.
	if resp.StatusCode == 401 || resp.StatusCode == 403 {
		return errors.New("Cloudflare rejected the service token for " + host + ". Check the token's client ID, secret and expiry, and that this application's Access policy includes the token.")
	}
	if resp.StatusCode >= 300 && resp.StatusCode < 400 {
		if location, err := url.Parse(resp.Header.Get("Location")); err == nil && strings.HasPrefix(location.Path, "/cdn-cgi/access/login") {
			return errors.New("Cloudflare asked for a browser sign-in at " + host + ", so it did not accept the service token. Give this Access application a policy with the action Service Auth that includes the token, and check the token's client ID, secret and expiry.")
		}
	}
	return errors.New(host + " answered, but not as an SSH service behind Cloudflare Access. Check that this hostname is the Access application publishing SSH through a Cloudflare Tunnel.")
}

// accessUnreachable is why no answer came from host. The token is sent only after its certificate
// was verified, so none of these sent it to a server that could not prove its name.
func accessUnreachable(host string, err error) string {
	var dns *net.DNSError
	var certificate *tls.CertificateVerificationError
	var timeout net.Error
	switch {
	case errors.As(err, &dns) && !dns.IsTimeout:
		return "The name " + host + " could not be found. Check how the hostname is spelled in the tunnel, and the phone's connection."
	case errors.As(err, &certificate):
		return host + " did not show a valid certificate for that name, so the service token was not sent. Check the hostname, and that this network does not intercept HTTPS."
	case errors.Is(err, context.DeadlineExceeded), errors.As(err, &timeout) && timeout.Timeout():
		return host + " did not answer in time. Check the phone's connection and try again."
	}
	return "Cloudflare could not be reached at " + host + ". Check the phone's connection and try again."
}

func (a *cloudflareAccess) hasDNS() bool         { return true }
func (a *cloudflareAccess) state() string        { return StateRunning }
func (a *cloudflareAccess) authURL() string      { return "" }
func (a *cloudflareAccess) problem() string      { return "" }
func (a *cloudflareAccess) advice() string       { return "" }
func (a *cloudflareAccess) addresses() string    { return strings.Join(a.config.hosts, ", ") }
func (a *cloudflareAccess) lastHandshake() int64 { return 0 }
func (a *cloudflareAccess) bytesIn() int64       { return a.rx.Load() }
func (a *cloudflareAccess) bytesOut() int64      { return a.tx.Load() }
func (a *cloudflareAccess) close()               { a.client.CloseIdleConnections() }

func accessDefaultTransport() *http.Transport {
	transport := http.DefaultTransport.(*http.Transport).Clone()
	transport.Proxy = nil
	// RFC 6455 upgrade, matching cloudflared; do not negotiate HTTP/2 extended CONNECT.
	transport.Protocols = new(http.Protocols)
	transport.Protocols.SetHTTP1(true)
	return transport
}
