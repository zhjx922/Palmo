// Package icon 用代码画出菜单栏图标（一只俯视的鼠标）。
// 应用图标是设计稿导出的图片，见 design/logo/。
package icon

import (
	"bytes"
	"image"
	"image/color"
	"image/png"
	"math"
)

// mouse 是一只俯视的鼠标：竖着的胶囊形机身，上半部分被一横一竖分成左右两个键。
type mouse struct {
	cx, cy float64 // 中心
	r, h   float64 // 半宽（也是两端的圆角半径）和半高
	t      float64 // 线条粗细
	filled bool    // 实心：机身填满，分隔线镂空；否则只画轮廓和分隔线
}

func (m mouse) contains(x, y float64) bool {
	if !inCapsule(x, y, m.cx, m.cy, m.r, m.h) {
		return false
	}
	splitY := m.cy - m.h*0.14
	onLine := math.Abs(y-splitY) <= m.t/2 || (math.Abs(x-m.cx) <= m.t/2 && y <= splitY)
	if m.filled {
		return !onLine
	}
	return onLine || !inCapsule(x, y, m.cx, m.cy, m.r-m.t, m.h-m.t)
}

// inCapsule 判断点是否在竖直的胶囊形里：半宽 r、半高 h，上下两端是半圆。
func inCapsule(x, y, cx, cy, r, h float64) bool {
	if r <= 0 || h <= 0 {
		return false
	}
	dy := math.Max(math.Abs(y-cy)-(h-r), 0)
	dx := x - cx
	return dx*dx+dy*dy <= r*r
}

// samples 是每个像素每条边上的采样点数，用来把边缘画平滑。
const samples = 4

// render 逐像素求值。shade 返回某一点的颜色（不预乘）和不透明度。
func render(size int, shade func(x, y float64) (c color.RGBA, alpha float64)) *image.NRGBA {
	img := image.NewNRGBA(image.Rect(0, 0, size, size))
	for py := 0; py < size; py++ {
		for px := 0; px < size; px++ {
			var r, g, b, a float64
			for sy := 0; sy < samples; sy++ {
				for sx := 0; sx < samples; sx++ {
					x := float64(px) + (float64(sx)+0.5)/samples
					y := float64(py) + (float64(sy)+0.5)/samples
					c, alpha := shade(x, y)
					r += float64(c.R) * alpha
					g += float64(c.G) * alpha
					b += float64(c.B) * alpha
					a += alpha
				}
			}
			if a == 0 {
				continue
			}
			n := float64(samples * samples)
			img.SetNRGBA(px, py, color.NRGBA{
				R: uint8(math.Round(r / a)),
				G: uint8(math.Round(g / a)),
				B: uint8(math.Round(b / a)),
				A: uint8(math.Round(a / n * 255)),
			})
		}
	}
	return img
}

// MenuBarSize 是菜单栏图标的边长（像素）。系统会把它缩到 16 pt 显示，留足了高分屏的余量。
const MenuBarSize = 64

// MenuBar 返回菜单栏用的模板图标：纯黑加透明度，系统会按菜单栏的明暗自动换色。
// 连着手机时是实心的，没连时只有轮廓，一眼能看出状态。
func MenuBar(connected bool) image.Image {
	const s = MenuBarSize
	m := mouse{cx: s / 2, cy: s / 2, r: s * 0.25, h: s * 0.42, t: s * 0.075, filled: connected}
	return render(s, func(x, y float64) (color.RGBA, float64) {
		if m.contains(x, y) {
			return color.RGBA{A: 255}, 1
		}
		return color.RGBA{}, 0
	})
}

// PNG 把图像编码成 PNG。
func PNG(img image.Image) []byte {
	var buf bytes.Buffer
	if err := png.Encode(&buf, img); err != nil {
		panic(err) // 写内存缓冲区不会失败
	}
	return buf.Bytes()
}
