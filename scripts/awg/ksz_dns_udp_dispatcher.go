// SPDX-License-Identifier: MIT
// KSZ bounded asynchronous DNS dispatcher. It is not enabled until the
// Android/AWG integration supplies an AWG-bound resolver and TUN reinjector.
package device

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
)

var (
	errKSZDNSDispatcherClosed = errors.New("KSZ_DNS_DISPATCHER_CLOSED")
	errKSZDNSQueueFull         = errors.New("KSZ_DNS_QUEUE_FULL")
)

type kszDNSPacketWriter interface {
	WritePacket(packet []byte) error
}

type kszDNSPacketWriterFunc func([]byte) error

func (f kszDNSPacketWriterFunc) WritePacket(packet []byte) error { return f(packet) }

type kszDNSUDPJob struct {
	packet []byte
}

type kszDNSUDPDispatcher struct {
	ctx       context.Context
	cancel    context.CancelFunc
	queue     chan kszDNSUDPJob
	resolver  kszDNSResolver
	writer    kszDNSPacketWriter
	wg        sync.WaitGroup
	closed    atomic.Bool
	processed atomic.Uint64
	failed    atomic.Uint64
}

// newKSZDNSUDPDispatcher creates a fixed-size worker pool and bounded queue.
// Submit never blocks the AWG TUN reader: a full queue returns errKSZDNSQueueFull.
func newKSZDNSUDPDispatcher(parent context.Context, queueDepth, workers int, resolver kszDNSResolver, writer kszDNSPacketWriter) (*kszDNSUDPDispatcher, error) {
	if parent == nil || queueDepth < 1 || workers < 1 || resolver == nil || writer == nil {
		return nil, errors.New("invalid KSZ DNS dispatcher configuration")
	}
	ctx, cancel := context.WithCancel(parent)
	d := &kszDNSUDPDispatcher{
		ctx: ctx, cancel: cancel, queue: make(chan kszDNSUDPJob, queueDepth),
		resolver: resolver, writer: writer,
	}
	d.wg.Add(workers)
	for i := 0; i < workers; i++ {
		go d.run()
	}
	return d, nil
}

func (d *kszDNSUDPDispatcher) Submit(packet []byte) error {
	if d == nil || d.closed.Load() {
		return errKSZDNSDispatcherClosed
	}
	job := kszDNSUDPJob{packet: append([]byte(nil), packet...)}
	select {
	case <-d.ctx.Done():
		return errKSZDNSDispatcherClosed
	case d.queue <- job:
		return nil
	default:
		return errKSZDNSQueueFull
	}
}

func (d *kszDNSUDPDispatcher) run() {
	defer d.wg.Done()
	for {
		select {
		case <-d.ctx.Done():
			return
		case job := <-d.queue:
			response, err := handleKSZDNSUDPQuery(d.ctx, job.packet, d.resolver)
			if err == nil {
				err = d.writer.WritePacket(response)
			}
			if err != nil {
				d.failed.Add(1)
				continue
			}
			d.processed.Add(1)
		}
	}
}

// Close cancels in-flight resolver calls and waits for all workers to exit.
func (d *kszDNSUDPDispatcher) Close() {
	if d == nil || !d.closed.CompareAndSwap(false, true) {
		return
	}
	d.cancel()
	d.wg.Wait()
}

func (d *kszDNSUDPDispatcher) Stats() (processed, failed uint64, queued int) {
	if d == nil {
		return 0, 0, 0
	}
	return d.processed.Load(), d.failed.Load(), len(d.queue)
}
