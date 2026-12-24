// Package lifecycle defines the single-owner contract between Android's VpnService
// and an embedded packet engine. It deliberately contains no Prizrak-Core calls yet.
package lifecycle

import (
	"errors"
	"fmt"
	"sync"
)

var (
	ErrAlreadyRunning = errors.New("packet engine is already running")
	ErrNotRunning     = errors.New("packet engine is not running")
	ErrInvalidFD      = errors.New("invalid TUN file descriptor")
	ErrEmptyConfig    = errors.New("empty engine config")
)

// Engine owns fd from the instant Start is entered, including when Start returns
// an error. Start must close it exactly once on every failure path. Stop must
// close the accepted fd exactly once before returning, even if other cleanup
// reports an error. Both methods must be synchronous with respect to TUN I/O.
type Engine interface {
	Start(fd int, config []byte) error
	Stop() error
}

// Supervisor serializes all engine lifecycle operations. The caller retains
// ownership of an FD rejected before Engine.Start is invoked.
type Supervisor struct {
	mu      sync.Mutex
	engine  Engine
	running bool
	fd      int
}

func New(engine Engine) (*Supervisor, error) {
	if engine == nil {
		return nil, errors.New("nil packet engine")
	}
	return &Supervisor{engine: engine, fd: -1}, nil
}

func (s *Supervisor) Start(fd int, config []byte) error {
	if fd < 0 { return ErrInvalidFD }
	if len(config) == 0 { return ErrEmptyConfig }

	s.mu.Lock()
	defer s.mu.Unlock()
	if s.running { return ErrAlreadyRunning }

	// The caller may reuse or mutate its input after Start returns.
	cfg := append([]byte(nil), config...)
	if err := s.engine.Start(fd, cfg); err != nil {
		// Engine owns and must close fd even on error. Keep inactive so a
		// subsequent start (including the same numeric FD) can be attempted.
		return fmt.Errorf("start packet engine: %w", err)
	}
	s.running = true
	s.fd = fd
	return nil
}

func (s *Supervisor) Stop() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.running { return ErrNotRunning }

	err := s.engine.Stop()
	// Engine.Stop guarantees FD closure before return, even on cleanup error.
	// Do not retry Stop and risk double-closing a recycled descriptor.
	s.running = false
	s.fd = -1
	if err != nil { return fmt.Errorf("stop packet engine: %w", err) }
	return nil
}

func (s *Supervisor) State() State {
	s.mu.Lock()
	defer s.mu.Unlock()
	return State{Running: s.running, FD: s.fd}
}

type State struct {
	Running bool
	FD      int
}
