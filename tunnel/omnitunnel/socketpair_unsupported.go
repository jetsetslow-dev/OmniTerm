//go:build !unix

package omnitunnel

import "errors"

// socketPair is unsupported off Unix: Windows (and the other non-Unix
// targets) has no AF_UNIX socketpair in the syscall package to hand a
// connection to the app with, so join fails with this error rather
// than the package not building. The app ships on Android and iOS,
// and its hosts are Linux and Darwin, all covered above.
func socketPair() ([2]int, error) {
	return [2]int{}, errors.New("socketpair is not supported on this platform")
}
