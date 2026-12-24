package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/jetsetslow-dev/omniterm/tunnel/omnitunnel"
	"github.com/slackhq/nebula/config"
)

func TestGeneratedPhoneIdentityWorksWithTheCarrier(t *testing.T) {
	dir := t.TempDir()
	if err := generateConfigs(dir, "10.0.2.2:4242"); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, "phone.json")
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if message := omnitunnel.CheckNebula(string(raw)); message != "" {
		t.Fatal(message)
	}
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0600 {
		t.Fatal("generated identity is not private")
	}
	// A pre-existing loose file (copied loosely between machines) is tightened on regeneration.
	if err := os.Chmod(path, 0644); err != nil {
		t.Fatal(err)
	}
	if err := generateConfigs(dir, "10.0.2.2:4242"); err != nil {
		t.Fatal(err)
	}
	info, err = os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0600 {
		t.Fatal("regenerated identity over a loose pre-existing file is not private")
	}
	for _, name := range []string{"lighthouse", "node"} {
		c := &config.C{}
		if err := c.Load(filepath.Join(dir, name+".json")); err != nil {
			t.Fatal(err)
		}
		if c.GetBool("lighthouse.am_lighthouse", false) != (name == "lighthouse") {
			t.Fatal("wrong discovery role")
		}
	}
}

func TestForwardsBridgeEachPortToItsTarget(t *testing.T) {
	one, err := parseForward("445=shares:445")
	if err != nil || len(one) != 1 || one[445] != "shares:445" {
		t.Fatalf("one port: %v %v", one, err)
	}
	span, err := parseForward("21100-21102=shares")
	if err != nil || len(span) != 3 || span[21100] != "shares:21100" || span[21102] != "shares:21102" {
		t.Fatalf("a range: %v %v", span, err)
	}
	for _, bad := range []string{"445", "445=", "x=shares:1", "10-5=shares", "21100-21102=shares:21", "445=shares", "0=shares:1", "70000=shares:1"} {
		if _, err := parseForward(bad); err == nil {
			t.Fatalf("%q was accepted", bad)
		}
	}
}

func TestTheNodeAcceptsTheSharePortsItForwards(t *testing.T) {
	dir := t.TempDir()
	if err := generateConfigs(dir, "10.0.2.2:4242"); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(filepath.Join(dir, "node.json"))
	if err != nil {
		t.Fatal(err)
	}
	for _, port := range []string{"22", "21", "445", "8080", "21100-21110"} {
		if !strings.Contains(string(raw), `"port": "`+port+`"`) {
			t.Fatalf("the node's firewall does not accept tcp %s", port)
		}
	}
}
