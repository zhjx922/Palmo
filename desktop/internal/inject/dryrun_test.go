package inject

import (
	"fmt"
	"reflect"
	"sync"
	"testing"
	"time"
)

type logSink struct {
	mu    sync.Mutex
	lines []string
}

func (s *logSink) logf(format string, args ...any) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.lines = append(s.lines, fmt.Sprintf(format, args...))
}

func (s *logSink) snapshot() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]string(nil), s.lines...)
}

func TestDryRunAggregatesBursts(t *testing.T) {
	sink := &logSink{}
	d := NewDryRun(sink.logf)

	d.Move(1.5, 0)
	d.Move(1.5, -0.5)
	d.Move(2, 0)
	d.Button(ButtonLeft, true) // 别的事件到来时，先把攒着的移动输出
	d.Move(-1, 0)
	d.Button(ButtonLeft, false)
	d.Scroll(0, 4)
	d.Scroll(0.5, 6)
	d.Wheel(0, -1)
	d.Flush()

	want := []string{
		"[dry-run] MOVE ×3  Δ=(+5.0, -0.5) pt  累计=(+5.0, -0.5) pt",
		"[dry-run] BUTTON 左键 按下",
		"[dry-run] MOVE ×1  Δ=(-1.0, +0.0) pt  累计=(+4.0, -0.5) pt",
		"[dry-run] BUTTON 左键 松开",
		"[dry-run] SCROLL ×2  内容位移=(+0.5, +10.0) pt",
		"[dry-run] WHEEL 内容位移=(+0, -1) 格",
	}
	if got := sink.snapshot(); !reflect.DeepEqual(got, want) {
		t.Errorf("日志不一致\n  得到 %q\n  期望 %q", got, want)
	}
	if dx, dy := d.MoveTotal(); dx != 4 || dy != -0.5 {
		t.Errorf("MoveTotal = (%v, %v)，期望 (4, -0.5)", dx, dy)
	}
}

func TestDryRunFlushesWhenIdle(t *testing.T) {
	sink := &logSink{}
	d := NewDryRun(sink.logf)
	d.Move(3, 4)

	deadline := time.Now().Add(5 * time.Second)
	for len(sink.snapshot()) == 0 {
		if time.Now().After(deadline) {
			t.Fatal("停止移动后没有自动输出汇总")
		}
		time.Sleep(10 * time.Millisecond)
	}
	want := []string{"[dry-run] MOVE ×1  Δ=(+3.0, +4.0) pt  累计=(+3.0, +4.0) pt"}
	if got := sink.snapshot(); !reflect.DeepEqual(got, want) {
		t.Errorf("得到 %q，期望 %q", got, want)
	}
}
