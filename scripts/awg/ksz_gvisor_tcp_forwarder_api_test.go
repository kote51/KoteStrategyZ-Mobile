// SPDX-License-Identifier: MIT
// Compile-time compatibility probe for the repository-pinned gVisor TCP forwarder API.
// This deliberately creates no live forwarding path; it prevents implementation
// against a newer, incompatible gVisor API from silently entering KSZ.
package device

import (
	"testing"

	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/waiter"
)

func TestKSZGVisorPinnedTCPForwarderAPISurface(t *testing.T) {
	s := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol},
	})
	defer s.Close()

	forwarder := tcp.NewForwarder(s, 0, 8, func(request *tcp.ForwarderRequest) {
		_ = request.ID()
		request.Complete(true)
	})
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, forwarder.HandlePacket)

	// Compile-check the endpoint-to-net.Conn bridge used by the planned relay.
	var queue waiter.Queue
	var endpoint tcpip.Endpoint
	_ = gonet.NewTCPConn(&queue, endpoint)
}
