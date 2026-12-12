// Package proto 实现手机 App 与 Mac 助手之间的二进制帧协议。
//
// 帧格式为 [len u8][type u8][payload]：len 是它后面的字节数（type 加 payload），
// 多字节整数一律小端。仓库根目录的 protocol/vectors.json 是两端共用的基准，
// 本包的测试逐条核对它。
package proto

import (
	"bufio"
	"encoding/binary"
	"fmt"
	"io"
	"strings"
)

// Version 是当前协议版本，握手时双方必须一致。
const Version = 1

// HELLO 里的端类型。
const (
	RolePhone   = 1
	RoleDesktop = 2
)

// 帧类型。
const (
	TypeHello  = 0x01
	TypePing   = 0x02
	TypePong   = 0x03
	TypeMove   = 0x10
	TypeButton = 0x11
	TypeScroll = 0x12
)

// BUTTON 帧的按键编号。
const (
	ButtonLeft   = 0
	ButtonRight  = 1
	ButtonMiddle = 2
)

// UnitsPerPoint 是 MOVE 和平滑 SCROLL 的定点精度：数值 16 表示 1 pt。
const UnitsPerPoint = 16

// MaxNameLen 是 HELLO 名称的最大字节数：一帧最多 255 字节，去掉 type、ver、role。
const MaxNameLen = 255 - 3

const scrollFlagNotch = 0x01

// Frame 是一条已解码的消息。具体类型都是值类型：Hello、Ping、Pong、Move、Button、Scroll。
type Frame interface {
	// Type 返回帧类型字节。
	Type() uint8
}

// Hello 在连接建立后双方各发一次。
type Hello struct {
	Ver  uint8
	Role uint8
	Name string
}

// Ping 由助手每秒发一次，手机回以相同序号的 Pong。
type Ping struct{ Seq uint32 }

// Pong 是手机对 Ping 的应答。
type Pong struct{ Seq uint32 }

// Move 是相对位移，单位 1/16 pt，+x 向右，+y 向下。
type Move struct{ DX, DY int16 }

// Button 是一次按键按下或松开。
type Button struct {
	Button uint8
	Down   bool
}

// Scroll 是内容位移，用屏幕坐标表示：+x 内容向右，+y 内容向下。
// Notch 为 false 时单位是 1/16 pt（平滑滚动），为 true 时是滚轮整格数。
type Scroll struct {
	DX, DY int16
	Notch  bool
}

func (Hello) Type() uint8  { return TypeHello }
func (Ping) Type() uint8   { return TypePing }
func (Pong) Type() uint8   { return TypePong }
func (Move) Type() uint8   { return TypeMove }
func (Button) Type() uint8 { return TypeButton }
func (Scroll) Type() uint8 { return TypeScroll }

// Points 把定点位移换算成 pt。
func (m Move) Points() (dx, dy float64) {
	return float64(m.DX) / UnitsPerPoint, float64(m.DY) / UnitsPerPoint
}

// Points 把平滑滚动的定点位移换算成 pt，只在 Notch 为 false 时有意义。
func (m Scroll) Points() (dx, dy float64) {
	return float64(m.DX) / UnitsPerPoint, float64(m.DY) / UnitsPerPoint
}

// Append 把 f 编码后追加到 dst。
func Append(dst []byte, f Frame) ([]byte, error) {
	switch m := f.(type) {
	case Hello:
		if len(m.Name) > MaxNameLen {
			return dst, fmt.Errorf("proto: HELLO 名称 %d 字节，超过上限 %d", len(m.Name), MaxNameLen)
		}
		dst = append(dst, byte(3+len(m.Name)), TypeHello, m.Ver, m.Role)
		return append(dst, m.Name...), nil
	case Ping:
		dst = append(dst, 5, TypePing)
		return binary.LittleEndian.AppendUint32(dst, m.Seq), nil
	case Pong:
		dst = append(dst, 5, TypePong)
		return binary.LittleEndian.AppendUint32(dst, m.Seq), nil
	case Move:
		dst = append(dst, 5, TypeMove)
		dst = binary.LittleEndian.AppendUint16(dst, uint16(m.DX))
		return binary.LittleEndian.AppendUint16(dst, uint16(m.DY)), nil
	case Button:
		return append(dst, 3, TypeButton, m.Button, boolByte(m.Down)), nil
	case Scroll:
		dst = append(dst, 6, TypeScroll)
		dst = binary.LittleEndian.AppendUint16(dst, uint16(m.DX))
		dst = binary.LittleEndian.AppendUint16(dst, uint16(m.DY))
		var flags byte
		if m.Notch {
			flags |= scrollFlagNotch
		}
		return append(dst, flags), nil
	default:
		return dst, fmt.Errorf("proto: 不支持编码 %T", f)
	}
}

// Encode 返回 f 的完整帧字节。
func Encode(f Frame) ([]byte, error) {
	return Append(nil, f)
}

func boolByte(b bool) byte {
	if b {
		return 1
	}
	return 0
}

// MalformedError 表示一个已知类型的帧负载过短，说明对端实现有误。
type MalformedError struct {
	Type uint8
	Len  int // 实际负载字节数
	Want int // 至少需要的字节数
}

func (e *MalformedError) Error() string {
	return fmt.Sprintf("proto: 类型 0x%02x 的帧负载只有 %d 字节，至少需要 %d 字节", e.Type, e.Len, e.Want)
}

// Reader 从字节流里逐帧解码。帧被拆到多次读取里也没关系。
type Reader struct {
	r   *bufio.Reader
	buf [255]byte

	// Skipped 是到目前为止跳过的未知类型帧数，调试用。
	Skipped int
}

// NewReader 创建解码器。它内部带缓冲，创建后不要再直接读 r。
func NewReader(r io.Reader) *Reader {
	return &Reader{r: bufio.NewReaderSize(r, 4096)}
}

// Next 返回下一条已知类型的帧。未知类型和空帧直接跳过，不算错误。
// 流在帧边界正常结束时返回 io.EOF，在一帧中间结束时返回 io.ErrUnexpectedEOF；
// 已知类型的帧负载过短时返回 *MalformedError。
func (d *Reader) Next() (Frame, error) {
	for {
		n, err := d.r.ReadByte()
		if err != nil {
			return nil, err
		}
		if n == 0 {
			continue
		}
		body := d.buf[:n]
		if _, err := io.ReadFull(d.r, body); err != nil {
			if err == io.EOF {
				err = io.ErrUnexpectedEOF
			}
			return nil, err
		}
		f, err := parse(body[0], body[1:])
		if err != nil {
			return nil, err
		}
		if f == nil {
			d.Skipped++
			continue
		}
		return f, nil
	}
}

// parse 解码一帧。未知类型返回 (nil, nil)。已知类型的负载允许比当前定义更长，
// 多出的字节忽略，这样以后给帧追加字段时旧版本仍能工作。
func parse(typ uint8, p []byte) (Frame, error) {
	need := func(n int) error {
		if len(p) < n {
			return &MalformedError{Type: typ, Len: len(p), Want: n}
		}
		return nil
	}
	switch typ {
	case TypeHello:
		if err := need(2); err != nil {
			return nil, err
		}
		return Hello{Ver: p[0], Role: p[1], Name: strings.ToValidUTF8(string(p[2:]), "�")}, nil
	case TypePing:
		if err := need(4); err != nil {
			return nil, err
		}
		return Ping{Seq: binary.LittleEndian.Uint32(p)}, nil
	case TypePong:
		if err := need(4); err != nil {
			return nil, err
		}
		return Pong{Seq: binary.LittleEndian.Uint32(p)}, nil
	case TypeMove:
		if err := need(4); err != nil {
			return nil, err
		}
		return Move{
			DX: int16(binary.LittleEndian.Uint16(p[0:])),
			DY: int16(binary.LittleEndian.Uint16(p[2:])),
		}, nil
	case TypeButton:
		if err := need(2); err != nil {
			return nil, err
		}
		return Button{Button: p[0], Down: p[1] != 0}, nil
	case TypeScroll:
		if err := need(5); err != nil {
			return nil, err
		}
		return Scroll{
			DX:    int16(binary.LittleEndian.Uint16(p[0:])),
			DY:    int16(binary.LittleEndian.Uint16(p[2:])),
			Notch: p[4]&scrollFlagNotch != 0,
		}, nil
	default:
		return nil, nil
	}
}
