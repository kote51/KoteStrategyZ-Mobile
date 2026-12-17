// SPDX-License-Identifier: MIT
package device

import (
	"context"
	"errors"
	"net"
	"syscall"
)

// DialPhysicalNetworkContext creates a TCP socket, binds it to the currently
// selected Android physical Network before connect(), then connects it.
// net.Dialer retains ownership of the original descriptor and closes it on
// every failed dial path; the JNI binder duplicates only its own descriptor.
func (device *Device) DialPhysicalNetworkContext(ctx context.Context, network, address string) (net.Conn, error) {
	if ctx == nil {
		return nil, errors.New("KSZ_DIRECT_TCP_CONTEXT_REQUIRED")
	}
	switch network {
	case "tcp", "tcp4", "tcp6":
	default:
		return nil, errors.New("KSZ_DIRECT_TCP_NETWORK_UNSUPPORTED")
	}

	dialer := net.Dialer{
		Control: func(_, _ string, raw syscall.RawConn) error {
			var bindErr error
			if err := raw.Control(func(fd uintptr) {
				bindErr = device.BindPhysicalNetworkSocket(int(fd))
			}); err != nil {
				return err
			}
			return bindErr
		},
	}
	networkID, generation, err := device.physicalNetworkSelection()
	if err != nil { return nil, err }
	dialer.Control = func(_, _ string, raw syscall.RawConn) error {
		var bindErr error
		if err := raw.Control(func(fd uintptr) {
			bindErr = device.BindPhysicalNetworkSocketForSelection(int(fd), networkID, generation)
		}); err != nil { return err }
		return bindErr
	}
	conn, err := dialer.DialContext(ctx, network, address)
	if err != nil {
		return nil, err
	}
	if err := device.VerifyPhysicalNetworkSocketForSelection(conn, networkID, generation); err != nil {
		_ = conn.Close()
		return nil, err
	}
	return conn, nil
}
