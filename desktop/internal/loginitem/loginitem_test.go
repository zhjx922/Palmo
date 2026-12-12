package loginitem

import "testing"

// 这些调用只读状态，不改登录项。测试进程不是 .app，所以不可能已经是登录项。
func TestStatusCanBeQueriedOutsideAnAppBundle(t *testing.T) {
	if Enabled() {
		t.Error("测试进程不应当是登录项")
	}
	if !Supported() {
		t.Skip("这个系统不支持 SMAppService")
	}
	if NeedsApproval() {
		t.Error("没登记过的程序不应当处于“等待批准”")
	}
}
