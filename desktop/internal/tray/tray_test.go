package tray

import (
	"strings"
	"testing"
)

func TestStatusText(t *testing.T) {
	cases := []struct {
		names []string
		want  string
	}{
		{nil, "未连接手机"},
		{[]string{"Xiaomi 15"}, "已连接：Xiaomi 15"},
		{[]string{"Pixel", "Xiaomi 15"}, "已连接 2 台手机"},
	}
	for _, c := range cases {
		if got := StatusText(c.names); got != c.want {
			t.Errorf("StatusText(%v) = %q，期望 %q", c.names, got, c.want)
		}
	}
}

func TestPhoneStateIsTrackedBeforeTheMenuExists(t *testing.T) {
	tr := New(Options{})
	// 菜单还没建好时状态变化不能阻塞，也不能丢
	for i := 0; i < 5; i++ {
		tr.SetPhone("a", "Xiaomi 15", true)
		tr.SetPermission(false)
	}
	tr.SetPhone("b", "Pixel", true)
	tr.SetPhone("a", "", false)
	names, permission := tr.snapshot()
	if len(names) != 1 || names[0] != "Pixel" {
		t.Errorf("手机列表 %v，期望只有 Pixel", names)
	}
	if permission {
		t.Error("权限状态应当是未授权")
	}
	select {
	case <-tr.changed:
	default:
		t.Error("应当有一次待处理的刷新")
	}
}

func TestPanelText(t *testing.T) {
	plain := PanelText([]string{"Xiaomi 15"}, true, false)
	if plain != "已连接：Xiaomi 15。" {
		t.Errorf("一切正常时只有状态一行，得到 %q", plain)
	}
	full := PanelText(nil, false, true)
	for _, want := range []string{"未连接手机", "辅助功能", "图标被系统藏起来了"} {
		if !strings.Contains(full, want) {
			t.Errorf("说明里缺少 %q：%q", want, full)
		}
	}
}
