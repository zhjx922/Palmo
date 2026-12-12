package inject

import (
	"reflect"
	"testing"
	"time"
)

type scrollCall struct {
	lines      bool
	vertical   int32
	horizontal int32
}

// fakeBackend 记录投递的事件。real 是“系统的真实光标位置”，默认不跟随投递，
// 用来模拟事件异步生效、刚投递完读到的还是旧位置的情况。
type fakeBackend struct {
	real    point
	follow  bool // 为 true 时投递移动后 real 立即更新
	screens []rect
	mouse   []mouseEvent
	scrolls []scrollCall
	reads   int
}

func (f *fakeBackend) cursor() (point, bool) {
	f.reads++
	return f.real, true
}

func (f *fakeBackend) displays() []rect { return f.screens }

func (f *fakeBackend) postMouse(ev mouseEvent) {
	f.mouse = append(f.mouse, ev)
	if f.follow {
		f.real = ev.pos
	}
}

func (f *fakeBackend) postScrollPixels(v, h int32) {
	f.scrolls = append(f.scrolls, scrollCall{vertical: v, horizontal: h})
}

func (f *fakeBackend) postScrollLines(v, h int32) {
	f.scrolls = append(f.scrolls, scrollCall{lines: true, vertical: v, horizontal: h})
}

type fakeClock struct{ t time.Time }

func (c *fakeClock) now() time.Time          { return c.t }
func (c *fakeClock) advance(d time.Duration) { c.t = c.t.Add(d) }

func newTestPointer() (*pointer, *fakeBackend, *fakeClock) {
	be := &fakeBackend{
		real:    point{100, 100},
		screens: []rect{{0, 0, 1512, 982}},
	}
	clock := &fakeClock{t: time.Unix(1_700_000_000, 0)}
	return newPointer(be, clock.now, 3, 500*time.Millisecond), be, clock
}

func TestMoveKeepsSubPointMotion(t *testing.T) {
	p, be, clock := newTestPointer()
	var sumDX int64
	for i := 0; i < 10; i++ {
		p.Move(0.25, -0.25)
		clock.advance(4 * time.Millisecond)
	}
	if len(be.mouse) != 10 {
		t.Fatalf("投递了 %d 个事件，期望 10 个", len(be.mouse))
	}
	for i, ev := range be.mouse {
		wantX := 100 + 0.25*float64(i+1)
		wantY := 100 - 0.25*float64(i+1)
		if ev.pos.x != wantX || ev.pos.y != wantY {
			t.Errorf("第 %d 个事件位置 (%v, %v)，期望 (%v, %v)", i, ev.pos.x, ev.pos.y, wantX, wantY)
		}
		if ev.kind != kindMove || ev.button != noButton || ev.clicks != 0 {
			t.Errorf("第 %d 个事件应当是纯移动: %+v", i, ev)
		}
		sumDX += ev.dx
	}
	// 10 × 0.25 = 2.5 pt：整数位移合计应为 2，剩下 0.5 留作余量。
	if sumDX != 2 {
		t.Errorf("整数位移合计 %d，期望 2", sumDX)
	}
	if be.reads != 1 {
		t.Errorf("连续移动期间读了 %d 次真实光标，期望只在开始时读 1 次", be.reads)
	}
}

func TestMoveResyncsAfterIdle(t *testing.T) {
	p, be, clock := newTestPointer()
	p.Move(10, 0)
	if got := be.mouse[0].pos; got != (point{110, 100}) {
		t.Fatalf("第一次移动到 %v", got)
	}

	// 空闲期间用户用别的设备把光标挪走了。
	clock.advance(resyncAfter + time.Millisecond)
	be.real = point{500, 400}
	p.Move(1, 1)
	if got := be.mouse[1].pos; got != (point{501, 401}) {
		t.Errorf("空闲后应当从真实位置继续，得到 %v", got)
	}

	// 间隔很短时不重新读取：真实位置（这里故意保持陈旧）不能把刚才的位移吃掉。
	clock.advance(resyncAfter / 2)
	p.Move(1, 1)
	if got := be.mouse[2].pos; got != (point{502, 402}) {
		t.Errorf("连续移动应当在自己的位置上累加，得到 %v", got)
	}
}

func TestDragUsesHeldButton(t *testing.T) {
	p, be, clock := newTestPointer()
	step := func() { clock.advance(5 * time.Millisecond) }

	p.Button(ButtonLeft, true)
	step()
	p.Move(5, 0)
	step()
	p.Button(ButtonRight, true)
	step()
	p.Move(5, 0) // 两个键都按着：按左键算
	step()
	p.Button(ButtonLeft, false)
	step()
	p.Move(5, 0) // 只剩右键
	step()
	p.Button(ButtonRight, false)
	step()
	p.Move(5, 0) // 没有按键

	type brief struct {
		kind   mouseKind
		button int
	}
	var got []brief
	for _, ev := range be.mouse {
		got = append(got, brief{ev.kind, ev.button})
	}
	want := []brief{
		{kindDown, ButtonLeft},
		{kindMove, ButtonLeft},
		{kindDown, ButtonRight},
		{kindMove, ButtonLeft},
		{kindUp, ButtonLeft},
		{kindMove, ButtonRight},
		{kindUp, ButtonRight},
		{kindMove, noButton},
	}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("事件序列\n  得到 %v\n  期望 %v", got, want)
	}
	if be.mouse[1].clicks != 1 {
		t.Errorf("拖拽事件的连击计数应为 1，得到 %d", be.mouse[1].clicks)
	}
}

func TestButtonIgnoresDuplicatesAndUnknown(t *testing.T) {
	p, be, _ := newTestPointer()
	p.Button(ButtonLeft, false) // 没按下就松开
	p.Button(ButtonLeft, true)
	p.Button(ButtonLeft, true) // 重复按下
	p.Button(7, true)          // 不存在的按键
	p.Button(-1, true)
	p.Button(ButtonLeft, false)
	p.Button(ButtonLeft, false) // 重复松开
	if len(be.mouse) != 2 {
		t.Fatalf("投递了 %d 个事件，期望 2 个: %+v", len(be.mouse), be.mouse)
	}
	if be.mouse[0].kind != kindDown || be.mouse[1].kind != kindUp {
		t.Errorf("应当是一次按下加一次松开: %+v", be.mouse)
	}
}

func TestClickCount(t *testing.T) {
	p, be, clock := newTestPointer()
	be.follow = true
	click := func(button int) (down, up int64) {
		p.Button(button, true)
		down = be.mouse[len(be.mouse)-1].clicks
		clock.advance(40 * time.Millisecond)
		p.Button(button, false)
		up = be.mouse[len(be.mouse)-1].clicks
		return down, up
	}
	expect := func(name string, button int, want int64) {
		t.Helper()
		if down, up := click(button); down != want || up != want {
			t.Errorf("%s: 按下/松开的连击计数是 %d/%d，期望都是 %d", name, down, up, want)
		}
	}

	expect("第一次单击", ButtonLeft, 1)
	clock.advance(150 * time.Millisecond)
	expect("双击", ButtonLeft, 2)
	clock.advance(150 * time.Millisecond)
	expect("三连击", ButtonLeft, 3)

	clock.advance(150 * time.Millisecond)
	expect("右键有自己的计数", ButtonRight, 1)

	clock.advance(600 * time.Millisecond) // 超过连按间隔
	expect("间隔太久，重新计数", ButtonLeft, 1)

	clock.advance(150 * time.Millisecond)
	p.Move(clickSlop+3, 0) // 两次点击之间光标挪远了
	clock.advance(50 * time.Millisecond)
	expect("位置变了，重新计数", ButtonLeft, 1)

	clock.advance(150 * time.Millisecond)
	p.Move(2, 0) // 轻微抖动仍然算连击
	clock.advance(50 * time.Millisecond)
	expect("小幅移动后仍是双击", ButtonLeft, 2)
}

func TestClampToDisplays(t *testing.T) {
	// 主屏 1512×982，右侧并排一块 1920×1080 的外接屏（顶边对齐）。
	screens := []rect{{0, 0, 1512, 982}, {1512, 0, 1920, 1080}}
	cases := []struct {
		name   string
		start  point
		dx, dy float64
		want   point
	}{
		{"屏内移动不受影响", point{100, 100}, 50, 60, point{150, 160}},
		{"向右跨到外接屏", point{1500, 500}, 100, 0, point{1600, 500}},
		{"主屏底边：沿边滑动", point{700, 970}, 30, 500, point{730, 982 - edgeInset}},
		{"主屏左上角", point{5, 5}, -100, -100, point{0, 0}},
		{"外接屏右下角", point{3400, 1070}, 500, 500, point{1512 + 1920 - edgeInset, 1080 - edgeInset}},
		{"外接屏比主屏高出的那一段可以到达", point{1600, 1000}, 0, 50, point{1600, 1050}},
		{"从外接屏下部向左：主屏在那个高度没有画面，被挡在外接屏左缘", point{1600, 1050}, -300, 0, point{1512, 1050}},
		{"当前位置不在任何屏幕里：回到最近的屏内位置", point{5000, 5000}, 1, 1, point{1512 + 1920 - edgeInset, 1080 - edgeInset}},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			p, be, _ := newTestPointer()
			be.screens = screens
			be.real = tc.start
			p.Move(tc.dx, tc.dy)
			if got := be.mouse[0].pos; got != tc.want {
				t.Errorf("得到 %v，期望 %v", got, tc.want)
			}
			// 顶到边缘时整数位移仍然按请求的位移上报。
			if ev := be.mouse[0]; ev.dx != int64(tc.dx) || ev.dy != int64(tc.dy) {
				t.Errorf("位移字段 (%d, %d)，期望 (%d, %d)", ev.dx, ev.dy, int64(tc.dx), int64(tc.dy))
			}
		})
	}
}

func TestClampWithoutDisplayInfo(t *testing.T) {
	p, be, _ := newTestPointer()
	be.screens = nil
	p.Move(-500, 0)
	if got := be.mouse[0].pos; got != (point{-400, 100}) {
		t.Errorf("拿不到显示器信息时不应限制位置，得到 %v", got)
	}
}

func TestScrollCarriesRemainder(t *testing.T) {
	p, be, _ := newTestPointer()
	for i := 0; i < 6; i++ {
		p.Scroll(-0.25, 0.5)
	}
	// 纵向 6×0.5 = 3：第 2、4、6 次各出 1；横向 6×(-0.25) = -1.5：第 4 次出 -1。
	want := []scrollCall{
		{vertical: 1},
		{vertical: 1, horizontal: -1},
		{vertical: 1},
	}
	if !reflect.DeepEqual(be.scrolls, want) {
		t.Errorf("得到 %+v，期望 %+v", be.scrolls, want)
	}
}

func TestScrollDirectionMapping(t *testing.T) {
	p, be, _ := newTestPointer()
	p.Scroll(3, 10) // 内容向右 3、向下 10
	p.Wheel(0, -1)  // 内容向上一格
	p.Wheel(2, 0)
	p.Wheel(0, 0) // 不产生事件
	want := []scrollCall{
		{vertical: 10, horizontal: 3},
		{lines: true, vertical: -3},
		{lines: true, horizontal: 6},
	}
	if !reflect.DeepEqual(be.scrolls, want) {
		t.Errorf("得到 %+v，期望 %+v", be.scrolls, want)
	}
}

func TestZeroMoveIsDropped(t *testing.T) {
	p, be, _ := newTestPointer()
	p.Move(0, 0)
	if len(be.mouse) != 0 || be.reads != 0 {
		t.Errorf("零位移不应产生事件或读取光标: %+v", be)
	}
}

func TestDefaults(t *testing.T) {
	p := newPointer(&fakeBackend{}, time.Now, 0, 0)
	if p.wheelLines != DefaultWheelLines {
		t.Errorf("wheelLines = %d", p.wheelLines)
	}
	if p.doubleClick != 500*time.Millisecond {
		t.Errorf("doubleClick = %v", p.doubleClick)
	}
}
