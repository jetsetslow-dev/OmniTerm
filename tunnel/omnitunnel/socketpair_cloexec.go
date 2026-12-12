//go:build linux || android

package omnitunnel

import "syscall"

// socketPair returns a connected AF_UNIX SOCK_STREAM pair, both ends
// close-on-exec, as Tunnel.join needs.
func socketPair() ([2]int, error) {
	return syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_STREAM|syscall.SOCK_CLOEXEC, 0)
}
