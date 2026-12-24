package lifecycle

import (
	"errors"
	"sync"
	"testing"
)

type fakeEngine struct {
	mu           sync.Mutex
	starts       []int
	closed       map[int]int
	startErr     error
	stopErr      error
	startEntered chan struct{}
	releaseStart chan struct{}
}

func newFake() *fakeEngine { return &fakeEngine{closed: map[int]int{}} }

func (f *fakeEngine) Start(fd int, _ []byte) error {
	f.mu.Lock()
	f.starts = append(f.starts, fd)
	startErr, entered, release := f.startErr, f.startEntered, f.releaseStart
	f.mu.Unlock()
	if entered != nil { close(entered); <-release }
	if startErr != nil { f.closeFD(fd); return startErr }
	return nil
}

func (f *fakeEngine) Stop() error {
	f.mu.Lock()
	fd := f.starts[len(f.starts)-1]
	err := f.stopErr
	f.mu.Unlock()
	f.closeFD(fd)
	return err
}

func (f *fakeEngine) closeFD(fd int) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.closed[fd]++
}

func (f *fakeEngine) closeCount(fd int) int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.closed[fd]
}

func TestStartStopAndSameFDRestart(t *testing.T) {
	engine := newFake()
	s, _ := New(engine)
	cfg := []byte("same-config")
	if err := s.Start(41, cfg); err != nil { t.Fatal(err) }
	if err := s.Stop(); err != nil { t.Fatal(err) }
	if engine.closeCount(41) != 1 { t.Fatalf("first close count = %d", engine.closeCount(41)) }

	// Android may recycle the same descriptor number; identical config must
	// still pass through a fresh engine Start after a completed Stop.
	if err := s.Start(41, cfg); err != nil { t.Fatal(err) }
	if err := s.Stop(); err != nil { t.Fatal(err) }
	if engine.closeCount(41) != 2 { t.Fatalf("second close count = %d", engine.closeCount(41)) }
	if got := s.State(); got.Running || got.FD != -1 { t.Fatalf("unexpected state: %+v", got) }
}

func TestDuplicateStartDoesNotTransferRejectedFD(t *testing.T) {
	engine := newFake()
	s, _ := New(engine)
	if err := s.Start(10, []byte("cfg")); err != nil { t.Fatal(err) }
	if err := s.Start(11, []byte("cfg")); !errors.Is(err, ErrAlreadyRunning) { t.Fatalf("got %v", err) }
	if engine.closeCount(11) != 0 { t.Fatal("rejected FD ownership was transferred") }
	if err := s.Stop(); err != nil { t.Fatal(err) }
	if engine.closeCount(10) != 1 { t.Fatal("accepted FD must close exactly once") }
}

func TestFailedStartReturnsInactiveAndEngineClosesFD(t *testing.T) {
	engine := newFake()
	engine.startErr = errors.New("synthetic TUN creation failure")
	s, _ := New(engine)
	if err := s.Start(12, []byte("cfg")); err == nil { t.Fatal("expected start failure") }
	if engine.closeCount(12) != 1 { t.Fatalf("failure close count = %d", engine.closeCount(12)) }
	if got := s.State(); got.Running || got.FD != -1 { t.Fatalf("unexpected state: %+v", got) }

	engine.startErr = nil
	if err := s.Start(12, []byte("cfg")); err != nil { t.Fatalf("restart with recycled FD: %v", err) }
	if err := s.Stop(); err != nil { t.Fatal(err) }
	if engine.closeCount(12) != 2 { t.Fatalf("total close count = %d", engine.closeCount(12)) }
}

func TestStopCleanupErrorStillLeavesStopped(t *testing.T) {
	engine := newFake()
	engine.stopErr = errors.New("synthetic cleanup error")
	s, _ := New(engine)
	if err := s.Start(13, []byte("cfg")); err != nil { t.Fatal(err) }
	if err := s.Stop(); err == nil { t.Fatal("expected cleanup error") }
	if engine.closeCount(13) != 1 { t.Fatal("FD was not closed on cleanup error") }
	if got := s.State(); got.Running || got.FD != -1 { t.Fatalf("unexpected state: %+v", got) }
}

func TestInvalidStartDoesNotTransferFD(t *testing.T) {
	engine := newFake()
	s, _ := New(engine)
	if err := s.Start(-1, []byte("cfg")); !errors.Is(err, ErrInvalidFD) { t.Fatalf("got %v", err) }
	if err := s.Start(20, nil); !errors.Is(err, ErrEmptyConfig) { t.Fatalf("got %v", err) }
	if len(engine.starts) != 0 { t.Fatal("engine called for invalid input") }
}
