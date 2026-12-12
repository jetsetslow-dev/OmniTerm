//go:build unix && !linux && !android && !darwin

package omnitunnel

import "syscall"

// socketPair returns a connected AF_UNIX SOCK_STREAM pair. On Unix
// platforms other than Linux, Android and Darwin there is no portable
// SOCK_CLOEXEC socket-type flag to rely on here, so the pair is created
// without one; these are not platforms the app ships on.
func socketPair() ([2]int, error) {
	return syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_STREAM, 0)
}
