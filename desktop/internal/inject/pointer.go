package inject

import (
	"math"
	"sync"
	"time"
)

// 这个文件是注入逻辑中与操作系统无关的部分：位置累加、显示器边界、拖拽判定、
// 双击计数、滚动余量。真正发事件的系统调用收在 backend 接口后面，所以这些逻辑
// 在没有「辅助功能」权限的环境里也能完整测试。

const (
	// resyncAfter：空闲超过这么久，下一次动作先读取系统的真实光标位置。
	// 连续移动期间不读，是因为事件是异步投递的，刚投递完就读可能读到旧位置，
	// 以旧位置为基准会吃掉上一次位移。
	resyncAfter = 100 * time.Millisecond

	// clickSlop：两次按下的位置相距不超过这么多 pt，才算同一处的连击。
	clickSlop = 5.0

	// edgeInset：光标能到达的最大坐标是显示器右/下边界内侧这么多 pt（最后一个像素之内）。
	edgeInset = 0.5

	// displayCacheTTL：显示器布局的缓存时间。
	displayCacheTTL = 2 * time.Second
)

type point struct{ x, y float64 }

// rect 是一块显示器在全局坐标系里的范围，原点在主显示器左上角，y 向下。
type rect struct{ x, y, w, h float64 }

type mouseKind int

const (
	kindMove mouseKind = iota // 移动；有按键按住时是拖拽
	kindDown
	kindUp
)

// noButton 表示移动时没有按键按住。
const noButton = -1

type mouseEvent struct {
	kind   mouseKind
	button int   // kindMove 时是按住的按键（noButton 表示没有），否则是被按下或松开的按键
	pos    point // 事件发生的位置
	clicks int64 // 连击计数：单击 1、双击 2……纯移动为 0
	dx, dy int64 // 整数位移，供直接读取位移的应用（如游戏视角）使用
}

// backend 是系统相关的最小操作集合。
type backend interface {
	cursor() (point, bool)
	displays() []rect
	postMouse(ev mouseEvent)
	postScrollPixels(vertical, horizontal int32)
	postScrollLines(vertical, horizontal int32)
}

// pointer 实现 Injector 的全部逻辑。
type pointer struct {
	be          backend
	now         func() time.Time
	wheelLines  int
	doubleClick time.Duration

	mu sync.Mutex

	pos        point
	havePos    bool
	lastActive time.Time
	remDX      float64 // 整数位移字段还没报出去的小数部分
	remDY      float64

	held        [3]bool
	clicks      [3]int64
	lastDown    [3]time.Time
	lastDownPos [3]point

	scrollRemV float64
	scrollRemH float64

	displayCache   []rect
	displayCacheAt time.Time
}

func newPointer(be backend, now func() time.Time, wheelLines int, doubleClick time.Duration) *pointer {
	if wheelLines <= 0 {
		wheelLines = DefaultWheelLines
	}
	if doubleClick <= 0 {
		doubleClick = 500 * time.Millisecond
	}
	return &pointer{be: be, now: now, wheelLines: wheelLines, doubleClick: doubleClick}
}

// current 返回这次动作应当使用的光标位置；调用时已持有锁。
// 连续操作期间用自己维护的浮点位置（不到 1 pt 的位移才不会丢），空闲一阵之后
// 以系统的真实位置为准，因为期间用户可能用别的鼠标或触控板动过光标。
func (p *pointer) current(now time.Time) (point, bool) {
	if !p.havePos || now.Sub(p.lastActive) > resyncAfter {
		if c, ok := p.be.cursor(); ok {
			p.pos = c
			p.havePos = true
			p.remDX, p.remDY = 0, 0
		}
	}
	p.lastActive = now
	return p.pos, p.havePos
}

func (p *pointer) Move(dxPt, dyPt float64) {
	if dxPt == 0 && dyPt == 0 {
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	now := p.now()
	cur, ok := p.current(now)
	if !ok {
		return
	}
	p.pos = p.clamp(cur, point{cur.x + dxPt, cur.y + dyPt}, now)

	// 整数位移按请求的位移累计，即使光标已经顶到屏幕边缘也照报，和真鼠标一致。
	p.remDX += dxPt
	p.remDY += dyPt
	idx, idy := math.Trunc(p.remDX), math.Trunc(p.remDY)
	p.remDX -= idx
	p.remDY -= idy

	ev := mouseEvent{kind: kindMove, button: noButton, pos: p.pos, dx: int64(idx), dy: int64(idy)}
	for b := range p.held {
		if p.held[b] { // 多个按键同时按住时按 左 > 右 > 中 的顺序取一个
			ev.button = b
			ev.clicks = p.clicks[b]
			break
		}
	}
	p.be.postMouse(ev)
}

func (p *pointer) Button(button int, down bool) {
	if button < 0 || button >= len(p.held) {
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.held[button] == down {
		return
	}
	now := p.now()
	pos, ok := p.current(now)
	if !ok {
		return
	}
	if down {
		// 系统不会替合成事件数连击次数；不自己维护的话，双击在很多应用里只算两次单击。
		last := p.lastDown[button]
		near := math.Hypot(pos.x-p.lastDownPos[button].x, pos.y-p.lastDownPos[button].y) <= clickSlop
		if !last.IsZero() && now.Sub(last) <= p.doubleClick && near {
			p.clicks[button]++
		} else {
			p.clicks[button] = 1
		}
		p.lastDown[button] = now
		p.lastDownPos[button] = pos
	}
	p.held[button] = down
	kind := kindUp
	if down {
		kind = kindDown
	}
	p.be.postMouse(mouseEvent{kind: kind, button: button, pos: pos, clicks: p.clicks[button]})
}

func (p *pointer) Scroll(dxPt, dyPt float64) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.scrollRemV += dyPt
	p.scrollRemH += dxPt
	v, h := math.Trunc(p.scrollRemV), math.Trunc(p.scrollRemH)
	if v == 0 && h == 0 {
		return
	}
	p.scrollRemV -= v
	p.scrollRemH -= h
	p.be.postScrollPixels(clampInt32(v), clampInt32(h))
}

func (p *pointer) Wheel(dx, dy int) {
	if dx == 0 && dy == 0 {
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.be.postScrollLines(clampInt32(float64(dy*p.wheelLines)), clampInt32(float64(dx*p.wheelLines)))
}

// clamp 把从 cur 移向 target 的结果限制在显示器范围内，规则和真鼠标一致：
//   - target 落在任何一块显示器里：直接到达，所以光标可以跨屏；
//   - 否则留在 cur 所在的那块显示器里，逐轴截断，表现为顶到边缘后沿边滑动；
//   - cur 自己也不在任何显示器里（比如刚拔掉外接屏）：取离 target 最近的屏内位置。
func (p *pointer) clamp(cur, target point, now time.Time) point {
	if p.displayCache == nil || now.Sub(p.displayCacheAt) > displayCacheTTL {
		p.displayCache = p.be.displays()
		p.displayCacheAt = now
	}
	for _, r := range p.displayCache {
		if r.contains(target) {
			return target
		}
	}
	for _, r := range p.displayCache {
		if r.contains(cur) {
			return r.nearest(target)
		}
	}
	best := target
	bestDist := math.Inf(1)
	for _, r := range p.displayCache {
		c := r.nearest(target)
		if d := math.Hypot(c.x-target.x, c.y-target.y); d < bestDist {
			best, bestDist = c, d
		}
	}
	return best
}

func (r rect) contains(pt point) bool {
	return pt.x >= r.x && pt.x < r.x+r.w && pt.y >= r.y && pt.y < r.y+r.h
}

// nearest 返回 r 之内离 pt 最近的光标位置。
func (r rect) nearest(pt point) point {
	return point{
		x: clampFloat(pt.x, r.x, r.x+r.w-edgeInset),
		y: clampFloat(pt.y, r.y, r.y+r.h-edgeInset),
	}
}

func clampFloat(v, lo, hi float64) float64 {
	if hi < lo {
		hi = lo
	}
	return math.Max(lo, math.Min(hi, v))
}

func clampInt32(v float64) int32 {
	return int32(math.Max(math.MinInt32, math.Min(math.MaxInt32, v)))
}
