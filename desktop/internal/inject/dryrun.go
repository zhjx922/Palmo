package inject

import (
	"sync"
	"time"
)

// dryRunIdle 是一段连续移动（或滚动）结束的判定间隔：这么久没有新事件就输出一行汇总。
const dryRunIdle = 150 * time.Millisecond

// dryRunMaxBurst 是一行汇总最多覆盖的时长，持续移动时每隔这么久输出一行。
const dryRunMaxBurst = time.Second

type burstKind int

const (
	burstNone burstKind = iota
	burstMove
	burstScroll
)

// DryRun 只把收到的动作写进日志，不产生任何鼠标事件，因此不需要「辅助功能」权限。
//
// MOVE 和平滑 SCROLL 每秒有上百条，逐条打印没法看，所以按“一段连续动作”汇总成一行，
// MOVE 另外给出启动以来的累计位移。
type DryRun struct {
	logf func(format string, args ...any)

	mu      sync.Mutex
	kind    burstKind
	count   int
	dx, dy  float64
	started time.Time
	timer   *time.Timer

	totalDX, totalDY float64
}

// NewDryRun 创建只打印日志的注入器。
func NewDryRun(logf func(format string, args ...any)) *DryRun {
	return &DryRun{logf: logf}
}

func (d *DryRun) Move(dxPt, dyPt float64) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.accumulate(burstMove, dxPt, dyPt)
	d.totalDX += dxPt
	d.totalDY += dyPt
}

func (d *DryRun) Scroll(dxPt, dyPt float64) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.accumulate(burstScroll, dxPt, dyPt)
}

func (d *DryRun) Button(button int, down bool) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.flush()
	action := "松开"
	if down {
		action = "按下"
	}
	d.logf("[dry-run] BUTTON %s %s", ButtonName(button), action)
}

func (d *DryRun) Wheel(dx, dy int) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.flush()
	d.logf("[dry-run] WHEEL 内容位移=(%+d, %+d) 格", dx, dy)
}

// Flush 立刻输出还没汇总的移动或滚动，退出前调用。
func (d *DryRun) Flush() {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.flush()
}

// MoveTotal 返回启动以来 MOVE 的累计位移。
func (d *DryRun) MoveTotal() (dx, dy float64) {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.totalDX, d.totalDY
}

// accumulate 把一条事件并入当前这一段；调用时已持有锁。
func (d *DryRun) accumulate(kind burstKind, dx, dy float64) {
	now := time.Now()
	if d.kind != kind || now.Sub(d.started) >= dryRunMaxBurst {
		d.flush()
	}
	if d.kind == burstNone {
		d.kind = kind
		d.started = now
	}
	d.count++
	d.dx += dx
	d.dy += dy
	if d.timer == nil {
		d.timer = time.AfterFunc(dryRunIdle, d.Flush)
	} else {
		d.timer.Reset(dryRunIdle)
	}
}

// flush 输出当前这一段的汇总；调用时已持有锁。
func (d *DryRun) flush() {
	switch d.kind {
	case burstMove:
		d.logf("[dry-run] MOVE ×%d  Δ=(%+.1f, %+.1f) pt  累计=(%+.1f, %+.1f) pt",
			d.count, d.dx, d.dy, d.totalDX, d.totalDY)
	case burstScroll:
		d.logf("[dry-run] SCROLL ×%d  内容位移=(%+.1f, %+.1f) pt", d.count, d.dx, d.dy)
	}
	d.kind = burstNone
	d.count = 0
	d.dx, d.dy = 0, 0
}
