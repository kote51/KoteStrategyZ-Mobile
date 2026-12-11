// SPDX-License-Identifier: MIT
package device

import (
	"context"
	"errors"
	"sync"
	"testing"
	"time"
)

func TestKSZDNSDispatcherProcessesAndReinjects(t *testing.T) {
	var mu sync.Mutex
	var written [][]byte
	d, err := newKSZDNSUDPDispatcher(context.Background(), 2, 1,
		kszDNSResolverFunc(func(_ context.Context, query []byte) ([]byte, error) {
			return testKSZDNSResponse(query), nil
		}),
		kszDNSPacketWriterFunc(func(packet []byte) error {
			mu.Lock()
			written = append(written, append([]byte(nil), packet...))
			mu.Unlock()
			return nil
		}))
	if err != nil { t.Fatal(err) }
	defer d.Close()
	if err := d.Submit(testKSZIPv4UDPQuery()); err != nil { t.Fatal(err) }
	deadline := time.Now().Add(time.Second)
	for time.Now().Before(deadline) {
		processed, _, _ := d.Stats()
		if processed == 1 { break }
		time.Sleep(time.Millisecond)
	}
	processed, failed, _ := d.Stats()
	if processed != 1 || failed != 0 { t.Fatalf("unexpected dispatcher stats: %d/%d", processed, failed) }
	mu.Lock()
	defer mu.Unlock()
	if len(written) != 1 || written[0][0]>>4 != 4 { t.Fatalf("expected one IPv4 response reinjection, got %d", len(written)) }
}

func TestKSZDNSDispatcherQueueIsBoundedAndSubmitDoesNotBlock(t *testing.T) {
	entered := make(chan struct{})
	release := make(chan struct{})
	d, err := newKSZDNSUDPDispatcher(context.Background(), 1, 1,
		kszDNSResolverFunc(func(_ context.Context, query []byte) ([]byte, error) {
			select { case <-entered: default: close(entered) }
			<-release
			return testKSZDNSResponse(query), nil
		}),
		kszDNSPacketWriterFunc(func([]byte) error { return nil }))
	if err != nil { t.Fatal(err) }
	defer func() { close(release); d.Close() }()
	if err := d.Submit(testKSZIPv4UDPQuery()); err != nil { t.Fatal(err) }
	select { case <-entered: case <-time.After(time.Second): t.Fatal("worker did not start") }
	if err := d.Submit(testKSZIPv4UDPQuery()); err != nil { t.Fatal(err) }
	if err := d.Submit(testKSZIPv4UDPQuery()); !errors.Is(err, errKSZDNSQueueFull) {
		t.Fatalf("expected bounded queue rejection, got %v", err)
	}
}

func TestKSZDNSDispatcherCloseCancelsResolverAndRejectsNewJobs(t *testing.T) {
	entered := make(chan struct{})
	d, err := newKSZDNSUDPDispatcher(context.Background(), 1, 1,
		kszDNSResolverFunc(func(ctx context.Context, _ []byte) ([]byte, error) {
			close(entered)
			<-ctx.Done()
			return nil, ctx.Err()
		}),
		kszDNSPacketWriterFunc(func([]byte) error { return nil }))
	if err != nil { t.Fatal(err) }
	if err := d.Submit(testKSZIPv4UDPQuery()); err != nil { t.Fatal(err) }
	select { case <-entered: case <-time.After(time.Second): t.Fatal("resolver did not start") }
	d.Close()
	if err := d.Submit(testKSZIPv4UDPQuery()); !errors.Is(err, errKSZDNSDispatcherClosed) {
		t.Fatalf("expected closed dispatcher rejection, got %v", err)
	}
}
