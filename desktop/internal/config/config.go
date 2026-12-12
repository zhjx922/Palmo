// Package config 保存助手自己的几个偏好设置。
package config

import (
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"sync"
)

// Config 是全部设置项。零值就是默认值。
type Config struct {
	// AutoLaunchPhoneApp：手机插上时如果 App 没开，替用户打开它。
	AutoLaunchPhoneApp bool `json:"autoLaunchPhoneApp"`
	// HiddenIconNoticed：已经告诉过用户“菜单栏图标被系统藏起来了”，以后不再主动弹窗。
	HiddenIconNoticed bool `json:"hiddenIconNoticed,omitempty"`
}

// Store 是落在磁盘上的一份设置，可以并发使用。
type Store struct {
	path string

	mu  sync.Mutex
	cfg Config
}

// Dir 返回助手存放设置和锁文件的目录：~/Library/Application Support/Palmo。
// 产品改名前用的是同一位置下的 VirtualMouse，第一次调用时搬过来，原来的设置不丢。
func Dir() (string, error) {
	base, err := os.UserConfigDir()
	if err != nil {
		return "", err
	}
	return migrateDir(filepath.Join(base, legacyDirName), filepath.Join(base, dirName)), nil
}

const (
	dirName       = "Palmo"
	legacyDirName = "VirtualMouse"
)

// migrateDir 在 newDir 还不存在、oldDir 存在时把 oldDir 改名成 newDir。
// 搬不动也不要紧，返回 newDir，助手按默认设置启动。
func migrateDir(oldDir, newDir string) string {
	if _, err := os.Stat(newDir); err == nil {
		return newDir
	}
	if info, err := os.Stat(oldDir); err == nil && info.IsDir() {
		_ = os.Rename(oldDir, newDir)
	}
	return newDir
}

// Open 读取 path 处的设置。文件不存在时得到默认值；文件损坏时同样得到默认值，
// 并返回错误供调用方记录，返回的 Store 仍然可用。
func Open(path string) (*Store, error) {
	s := &Store{path: path}
	data, err := os.ReadFile(path)
	if errors.Is(err, fs.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return s, fmt.Errorf("读取设置 %s 失败：%w", path, err)
	}
	if err := json.Unmarshal(data, &s.cfg); err != nil {
		s.cfg = Config{}
		return s, fmt.Errorf("设置文件 %s 内容无效，已改用默认设置：%w", path, err)
	}
	return s, nil
}

// Get 返回当前设置。
func (s *Store) Get() Config {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.cfg
}

// Update 修改设置并写回磁盘。写盘失败时内存里的设置仍然生效，只是下次启动会丢。
func (s *Store) Update(change func(*Config)) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	change(&s.cfg)
	data, err := json.MarshalIndent(s.cfg, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(s.path), 0o755); err != nil {
		return fmt.Errorf("保存设置失败：%w", err)
	}
	// 先写临时文件再改名，中途断电也不会留下半个文件
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, append(data, '\n'), 0o644); err != nil {
		return fmt.Errorf("保存设置失败：%w", err)
	}
	if err := os.Rename(tmp, s.path); err != nil {
		os.Remove(tmp)
		return fmt.Errorf("保存设置失败：%w", err)
	}
	return nil
}
