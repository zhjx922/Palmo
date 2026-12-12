package proto

import (
	"bytes"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"os"
	"strings"
	"testing"
	"testing/iotest"
)

// 两端共用的测试向量，相对本包目录。
const vectorsPath = "../../../protocol/vectors.json"

type vector struct {
	Name string          `json:"name"`
	Hex  string          `json:"hex"`
	Msg  json.RawMessage `json:"msg"`
}

type vectorMsg struct {
	Type   string `json:"type"`
	Ver    uint8  `json:"ver"`
	Role   uint8  `json:"role"`
	Name   string `json:"name"`
	Seq    uint32 `json:"seq"`
	DX     int16  `json:"dx"`
	DY     int16  `json:"dy"`
	Button uint8  `json:"button"`
	Down   bool   `json:"down"`
	Notch  bool   `json:"notch"`
}

func (m vectorMsg) frame(t *testing.T) Frame {
	t.Helper()
	switch m.Type {
	case "hello":
		return Hello{Ver: m.Ver, Role: m.Role, Name: m.Name}
	case "ping":
		return Ping{Seq: m.Seq}
	case "pong":
		return Pong{Seq: m.Seq}
	case "move":
		return Move{DX: m.DX, DY: m.DY}
	case "button":
		return Button{Button: m.Button, Down: m.Down}
	case "scroll":
		return Scroll{DX: m.DX, DY: m.DY, Notch: m.Notch}
	default:
		t.Fatalf("向量里出现了未知的消息类型 %q", m.Type)
		return nil
	}
}

func loadVectors(t *testing.T) []vector {
	t.Helper()
	data, err := os.ReadFile(vectorsPath)
	if err != nil {
		t.Fatalf("读取测试向量失败: %v", err)
	}
	var file struct {
		Version int      `json:"version"`
		Frames  []vector `json:"frames"`
	}
	if err := json.Unmarshal(data, &file); err != nil {
		t.Fatalf("解析测试向量失败: %v", err)
	}
	if file.Version != Version {
		t.Fatalf("向量文件是协议版本 %d，本实现是 %d", file.Version, Version)
	}
	if len(file.Frames) == 0 {
		t.Fatal("向量文件是空的")
	}
	return file.Frames
}

func decodeMsg(t *testing.T, raw json.RawMessage) vectorMsg {
	t.Helper()
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields() // 向量里多出本测试不认识的字段时立刻报错，避免悄悄漏测
	var m vectorMsg
	if err := dec.Decode(&m); err != nil {
		t.Fatalf("解析 msg 失败: %v (%s)", err, raw)
	}
	return m
}

func TestVectors(t *testing.T) {
	seen := map[string]bool{}
	for _, v := range loadVectors(t) {
		t.Run(v.Name, func(t *testing.T) {
			msg := decodeMsg(t, v.Msg)
			seen[msg.Type] = true
			want := msg.frame(t)
			wire, err := hex.DecodeString(v.Hex)
			if err != nil {
				t.Fatalf("hex 无效: %v", err)
			}

			got, err := Encode(want)
			if err != nil {
				t.Fatalf("Encode: %v", err)
			}
			if !bytes.Equal(got, wire) {
				t.Errorf("编码不一致\n  得到 %x\n  期望 %x", got, wire)
			}

			r := NewReader(bytes.NewReader(wire))
			f, err := r.Next()
			if err != nil {
				t.Fatalf("解码: %v", err)
			}
			if f != want {
				t.Errorf("解码不一致\n  得到 %#v\n  期望 %#v", f, want)
			}
			if _, err := r.Next(); err != io.EOF {
				t.Errorf("帧后应当是 io.EOF，得到 %v", err)
			}
		})
	}
	for _, typ := range []string{"hello", "ping", "pong", "move", "button", "scroll"} {
		if !seen[typ] {
			t.Errorf("向量文件没有覆盖 %s 帧", typ)
		}
	}
}

// 把所有向量拼成一条流，每次只给解码器 1 个字节，模拟帧被拆到多次读取里。
func TestReaderSplitReads(t *testing.T) {
	var stream []byte
	var want []Frame
	for _, v := range loadVectors(t) {
		wire, err := hex.DecodeString(v.Hex)
		if err != nil {
			t.Fatal(err)
		}
		stream = append(stream, wire...)
		want = append(want, decodeMsg(t, v.Msg).frame(t))
	}
	r := NewReader(iotest.OneByteReader(bytes.NewReader(stream)))
	for i, w := range want {
		f, err := r.Next()
		if err != nil {
			t.Fatalf("第 %d 帧: %v", i, err)
		}
		if f != w {
			t.Fatalf("第 %d 帧: 得到 %#v，期望 %#v", i, f, w)
		}
	}
	if _, err := r.Next(); err != io.EOF {
		t.Fatalf("流结束时应当是 io.EOF，得到 %v", err)
	}
}

func TestReaderSkipsUnknownAndEmptyFrames(t *testing.T) {
	stream := []byte{
		0x03, 0x7f, 0xaa, 0xbb, // 未知类型 0x7f，2 字节负载
		0x00,       // 空帧
		0x01, 0x13, // 未知类型 0x13（预留的 KEY），无负载
		0x05, 0x10, 0x10, 0x00, 0xe0, 0xff, // MOVE
	}
	r := NewReader(bytes.NewReader(stream))
	f, err := r.Next()
	if err != nil {
		t.Fatal(err)
	}
	if want := (Move{DX: 16, DY: -32}); f != want {
		t.Fatalf("得到 %#v，期望 %#v", f, want)
	}
	if r.Skipped != 2 {
		t.Errorf("Skipped = %d，期望 2", r.Skipped)
	}
	if _, err := r.Next(); err != io.EOF {
		t.Errorf("得到 %v，期望 io.EOF", err)
	}
}

func TestReaderTruncatedFrame(t *testing.T) {
	r := NewReader(bytes.NewReader([]byte{0x05, 0x10, 0x10}))
	if _, err := r.Next(); err != io.ErrUnexpectedEOF {
		t.Fatalf("得到 %v，期望 io.ErrUnexpectedEOF", err)
	}
}

func TestReaderMalformedKnownFrame(t *testing.T) {
	r := NewReader(bytes.NewReader([]byte{0x04, 0x10, 0x01, 0x02, 0x03})) // MOVE 只有 3 字节负载
	_, err := r.Next()
	var me *MalformedError
	if !errors.As(err, &me) {
		t.Fatalf("得到 %v，期望 *MalformedError", err)
	}
	if me.Type != TypeMove || me.Len != 3 || me.Want != 4 {
		t.Errorf("错误内容不对: %+v", me)
	}
}

// 已知类型的帧比当前定义更长时，多出的字节应当被忽略（给以后追加字段留余地）。
func TestReaderIgnoresTrailingBytes(t *testing.T) {
	r := NewReader(bytes.NewReader([]byte{0x07, 0x10, 0x10, 0x00, 0xe0, 0xff, 0x99, 0x98}))
	f, err := r.Next()
	if err != nil {
		t.Fatal(err)
	}
	if want := (Move{DX: 16, DY: -32}); f != want {
		t.Fatalf("得到 %#v，期望 %#v", f, want)
	}
}

func TestHelloNameLimits(t *testing.T) {
	longest := strings.Repeat("a", MaxNameLen)
	wire, err := Encode(Hello{Ver: Version, Role: RoleDesktop, Name: longest})
	if err != nil {
		t.Fatalf("最长名称应当可以编码: %v", err)
	}
	if len(wire) != 256 || wire[0] != 255 {
		t.Errorf("最长帧应为 256 字节且 len=255，得到 %d 字节、len=%d", len(wire), wire[0])
	}
	f, err := NewReader(bytes.NewReader(wire)).Next()
	if err != nil {
		t.Fatal(err)
	}
	if f.(Hello).Name != longest {
		t.Error("最长名称往返后不一致")
	}
	if _, err := Encode(Hello{Name: longest + "a"}); err == nil {
		t.Error("超长名称应当编码失败")
	}
}

func TestHelloInvalidUTF8NameIsSanitized(t *testing.T) {
	f, err := NewReader(bytes.NewReader([]byte{0x05, 0x01, 0x01, 0x01, 0xff, 0x41})).Next()
	if err != nil {
		t.Fatal(err)
	}
	if got, want := f.(Hello).Name, "�A"; got != want {
		t.Errorf("得到 %q，期望 %q", got, want)
	}
}

func TestPoints(t *testing.T) {
	if dx, dy := (Move{DX: 16, DY: -8}).Points(); dx != 1 || dy != -0.5 {
		t.Errorf("Move.Points = (%v, %v)", dx, dy)
	}
	if dx, dy := (Scroll{DX: -16, DY: 160}).Points(); dx != -1 || dy != 10 {
		t.Errorf("Scroll.Points = (%v, %v)", dx, dy)
	}
}
