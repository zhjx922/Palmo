package main

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"unicode/utf8"
)

func TestIsBundleExecutable(t *testing.T) {
	cases := map[string]bool{
		"/Applications/Palmo.app/Contents/MacOS/Palmo":  true,
		"/Users/me/dist/Palmo.app/Contents/MacOS/palmo": true,
		"/Users/me/desktop/build/palmo":                 false,
		"/usr/local/bin/palmo":                          false,
		"/tmp/Contents/MacOS/palmo":                     false,
		"/tmp/Fake.app/MacOS/palmo":                     false,
	}
	for path, want := range cases {
		if got := isBundleExecutable(path); got != want {
			t.Errorf("isBundleExecutable(%q) = %v，期望 %v", path, got, want)
		}
	}
}

func TestOnlyOneInstanceHoldsTheLock(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sub", "palmo.lock")
	release, err := lockFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := lockFile(path); !errors.Is(err, errAlreadyRunning) {
		t.Fatalf("第二次加锁得到 %v，期望 errAlreadyRunning", err)
	}
	release()
	again, err := lockFile(path)
	if err != nil {
		t.Fatalf("释放后应当能重新加锁：%v", err)
	}
	again()
}

func TestLogFileIsRotatedWhenLarge(t *testing.T) {
	dir := t.TempDir()
	f, path, err := openLogFileIn(dir)
	if err != nil {
		t.Fatal(err)
	}
	f.WriteString("first\n")
	f.Close()

	// 小文件接着写
	f, _, err = openLogFileIn(dir)
	if err != nil {
		t.Fatal(err)
	}
	f.WriteString("second\n")
	f.Close()
	if data, _ := os.ReadFile(path); string(data) != "first\nsecond\n" {
		t.Errorf("日志应当追加，得到 %q", data)
	}

	// 超过上限就换新文件，旧的留一份
	if err := os.WriteFile(path, make([]byte, maxLogBytes+1), 0o644); err != nil {
		t.Fatal(err)
	}
	f, _, err = openLogFileIn(dir)
	if err != nil {
		t.Fatal(err)
	}
	f.Close()
	if info, err := os.Stat(path); err != nil || info.Size() != 0 {
		t.Errorf("新日志应当是空的：%v %v", info, err)
	}
	if info, err := os.Stat(path + ".1"); err != nil || info.Size() != maxLogBytes+1 {
		t.Errorf("旧日志应当改名保留：%v %v", info, err)
	}
}

func TestTruncateUTF8(t *testing.T) {
	cases := []struct {
		in   string
		max  int
		want string
	}{
		{"Mac", 64, "Mac"},
		{"MacBook Pro", 7, "MacBook"},
		{"掌驭鼠标", 12, "掌驭鼠标"}, // 每个汉字 3 字节，正好放下
		{"掌驭鼠标", 11, "掌驭鼠"},  // 不能把最后一个字截成半个
		{"掌驭鼠标", 10, "掌驭鼠"},
		{"掌驭鼠标", 2, ""},
		{"a虚", 2, "a"},
	}
	for _, tc := range cases {
		got := truncateUTF8(tc.in, tc.max)
		if got != tc.want {
			t.Errorf("truncateUTF8(%q, %d) = %q，期望 %q", tc.in, tc.max, got, tc.want)
		}
		if !utf8.ValidString(got) || len(got) > tc.max {
			t.Errorf("truncateUTF8(%q, %d) 的结果 %q 不合法", tc.in, tc.max, got)
		}
	}
}

func TestComputerNameFitsHello(t *testing.T) {
	name := computerName()
	if name == "" || len(name) > maxNameBytes || !utf8.ValidString(name) || strings.ContainsAny(name, "\r\n") {
		t.Errorf("computerName() = %q", name)
	}
}
