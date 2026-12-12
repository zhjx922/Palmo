package config

import (
	"os"
	"path/filepath"
	"testing"
)

func TestMissingFileMeansDefaults(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "nope", "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	if s.Get() != (Config{}) {
		t.Errorf("得到 %+v，期望默认值", s.Get())
	}
}

func TestUpdateIsPersisted(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sub", "config.json")
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := s.Update(func(c *Config) { c.AutoLaunchPhoneApp = true }); err != nil {
		t.Fatal(err)
	}
	if !s.Get().AutoLaunchPhoneApp {
		t.Error("修改没有生效")
	}

	again, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if !again.Get().AutoLaunchPhoneApp {
		t.Error("重新打开后设置丢了")
	}
	if _, err := os.Stat(path + ".tmp"); !os.IsNotExist(err) {
		t.Errorf("临时文件没有清理：%v", err)
	}
}

func TestCorruptFileFallsBackToDefaults(t *testing.T) {
	path := filepath.Join(t.TempDir(), "config.json")
	if err := os.WriteFile(path, []byte("{not json"), 0o644); err != nil {
		t.Fatal(err)
	}
	s, err := Open(path)
	if err == nil {
		t.Error("损坏的文件应当报错")
	}
	if s == nil || s.Get() != (Config{}) {
		t.Fatalf("应当得到可用的默认设置，得到 %+v", s)
	}
	// 之后照常可以保存，把坏文件盖掉
	if err := s.Update(func(c *Config) { c.AutoLaunchPhoneApp = true }); err != nil {
		t.Fatal(err)
	}
	again, err := Open(path)
	if err != nil || !again.Get().AutoLaunchPhoneApp {
		t.Errorf("保存后重新打开：%+v，%v", again.Get(), err)
	}
}

func TestUnknownFieldsAreIgnored(t *testing.T) {
	path := filepath.Join(t.TempDir(), "config.json")
	os.WriteFile(path, []byte(`{"autoLaunchPhoneApp": true, "fromANewerVersion": 3}`), 0o644)
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if !s.Get().AutoLaunchPhoneApp {
		t.Error("认识的字段应当照常读取")
	}
}

func TestMigrateDirMovesTheOldSettings(t *testing.T) {
	base := t.TempDir()
	oldDir := filepath.Join(base, "VirtualMouse")
	newDir := filepath.Join(base, "Palmo")
	if err := os.MkdirAll(oldDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(oldDir, "config.json"), []byte(`{"autoLaunchPhoneApp":true}`), 0o644); err != nil {
		t.Fatal(err)
	}
	if got := migrateDir(oldDir, newDir); got != newDir {
		t.Fatalf("migrateDir = %q", got)
	}
	data, err := os.ReadFile(filepath.Join(newDir, "config.json"))
	if err != nil || string(data) != `{"autoLaunchPhoneApp":true}` {
		t.Fatalf("设置没搬过来：%q %v", data, err)
	}
	if _, err := os.Stat(oldDir); !os.IsNotExist(err) {
		t.Fatal("旧目录还在")
	}
}

func TestMigrateDirKeepsAnExistingNewDir(t *testing.T) {
	base := t.TempDir()
	oldDir := filepath.Join(base, "VirtualMouse")
	newDir := filepath.Join(base, "Palmo")
	for _, d := range []string{oldDir, newDir} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	migrateDir(oldDir, newDir)
	if _, err := os.Stat(oldDir); err != nil {
		t.Fatal("新目录已存在时不该动旧目录")
	}
}
