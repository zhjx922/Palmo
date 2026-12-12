//go:build darwin

package inject

import (
	"testing"
	"time"
)

// CGEventType 和 CGMouseButton 的数值来自 CGEventTypes.h。这里用字面量核对，
// 防止内部的事件种类到系统常量的映射被改错。
func TestQuartzEventMapping(t *testing.T) {
	const (
		leftDown, leftUp, rightDown, rightUp  = 1, 2, 3, 4
		mouseMoved, leftDragged, rightDragged = 5, 6, 7
		otherDown, otherUp, otherDragged      = 25, 26, 27
		cgLeft, cgRight, cgCenter             = 0, 1, 2
	)
	cases := []struct {
		name       string
		kind       mouseKind
		button     int
		wantType   int
		wantButton int
	}{
		{"纯移动", kindMove, noButton, mouseMoved, cgLeft},
		{"左键拖拽", kindMove, ButtonLeft, leftDragged, cgLeft},
		{"右键拖拽", kindMove, ButtonRight, rightDragged, cgRight},
		{"中键拖拽", kindMove, ButtonMiddle, otherDragged, cgCenter},
		{"左键按下", kindDown, ButtonLeft, leftDown, cgLeft},
		{"左键松开", kindUp, ButtonLeft, leftUp, cgLeft},
		{"右键按下", kindDown, ButtonRight, rightDown, cgRight},
		{"右键松开", kindUp, ButtonRight, rightUp, cgRight},
		{"中键按下", kindDown, ButtonMiddle, otherDown, cgCenter},
		{"中键松开", kindUp, ButtonMiddle, otherUp, cgCenter},
	}
	for _, tc := range cases {
		typ, button := quartzMouseEvent(tc.kind, tc.button)
		if typ != tc.wantType || button != tc.wantButton {
			t.Errorf("%s: 得到事件类型 %d、按键 %d，期望 %d、%d", tc.name, typ, button, tc.wantType, tc.wantButton)
		}
	}
}

// 只调用不需要权限、也不会产生事件的系统查询，确认 cgo 这一层能正常工作。
func TestQuartzReadOnlyQueries(t *testing.T) {
	be := quartzBackend{}
	screens := be.displays()
	if len(screens) == 0 {
		t.Skip("没有活动显示器（不在图形会话里）")
	}
	for i, r := range screens {
		if r.w <= 0 || r.h <= 0 {
			t.Errorf("第 %d 块显示器的尺寸无效: %+v", i, r)
		}
	}

	pos, ok := be.cursor()
	if !ok {
		t.Fatal("读取光标位置失败")
	}
	inside := false
	for _, r := range screens {
		inside = inside || r.contains(pos)
	}
	if !inside {
		t.Errorf("光标 %+v 不在任何显示器 %+v 之内", pos, screens)
	}
	if _, _, err := CursorPosition(); err != nil {
		t.Errorf("CursorPosition: %v", err)
	}

	q, err := NewQuartz(QuartzOptions{})
	if err != nil {
		t.Fatal(err)
	}
	if q.wheelLines != DefaultWheelLines {
		t.Errorf("wheelLines = %d", q.wheelLines)
	}
	if q.doubleClick < 100*time.Millisecond || q.doubleClick > 5*time.Second {
		t.Errorf("连按间隔 %v 不合理", q.doubleClick)
	}
	t.Logf("显示器 %+v，光标 %+v，连按间隔 %v，当前进程是否有「辅助功能」权限：%v",
		screens, pos, q.doubleClick, PostEventAllowed())
}
