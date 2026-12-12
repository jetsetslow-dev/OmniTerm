//go:build darwin

package omnitunnel

import "golang.org/x/sys/unix"

// socketPair returns a connected AF_UNIX SOCK_STREAM pair, both ends
// close-on-exec, as Tunnel.join needs. Darwin has no SOCK_CLOEXEC
// socket-type flag (neither syscall nor x/sys/unix defines one for
// darwin), so the pair is created plain and FD_CLOEXEC is set on
// both ends straight after, before either fd is handed out.
func socketPair() ([2]int, error) {
	fds, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_STREAM, 0)
	if err != nil {
		return fds, err
	}
	unix.CloseOnExec(fds[0])
	unix.CloseOnExec(fds[1])
	return fds, nil
}
