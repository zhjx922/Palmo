package icon

import (
	"bytes"
	"image"
	"image/color"
	"image/png"
	"testing"
)

// coverage 返回不透明度的总和，以及是否所有可见像素都是纯黑。
func coverage(img image.Image) (sum int, allBlack bool) {
	allBlack = true
	b := img.Bounds()
	for y := b.Min.Y; y < b.Max.Y; y++ {
		for x := b.Min.X; x < b.Max.X; x++ {
			c := color.NRGBAModel.Convert(img.At(x, y)).(color.NRGBA)
			sum += int(c.A)
			if c.A > 0 && (c.R != 0 || c.G != 0 || c.B != 0) {
				allBlack = false
			}
		}
	}
	return sum, allBlack
}

func alphaAt(img image.Image, x, y int) uint8 {
	return color.NRGBAModel.Convert(img.At(x, y)).(color.NRGBA).A
}

func TestMenuBarIconIsATemplateImage(t *testing.T) {
	idle, connected := MenuBar(false), MenuBar(true)
	for name, img := range map[string]image.Image{"未连接": idle, "已连接": connected} {
		if got := img.Bounds().Size(); got != image.Pt(MenuBarSize, MenuBarSize) {
			t.Errorf("%s：尺寸 %v", name, got)
		}
		sum, black := coverage(img)
		if !black {
			t.Errorf("%s：模板图标只能有黑色", name)
		}
		if sum == 0 {
			t.Errorf("%s：图标是空的", name)
		}
		if alphaAt(img, 0, 0) != 0 || alphaAt(img, MenuBarSize-1, MenuBarSize-1) != 0 {
			t.Errorf("%s：四角应当透明", name)
		}
	}
	idleSum, _ := coverage(idle)
	connectedSum, _ := coverage(connected)
	if connectedSum < idleSum*3/2 {
		t.Errorf("已连接的图标应当明显更实：%d 对 %d", connectedSum, idleSum)
	}
	// 轮廓图标的机身中间是空的，实心图标是满的
	c := MenuBarSize / 2
	if alphaAt(idle, c-8, c+12) != 0 {
		t.Error("未连接时机身内部应当透明")
	}
	if alphaAt(connected, c-8, c+12) != 255 {
		t.Error("已连接时机身内部应当填满")
	}
}

func TestPNGRoundTrip(t *testing.T) {
	decoded, err := png.Decode(bytes.NewReader(PNG(MenuBar(true))))
	if err != nil {
		t.Fatal(err)
	}
	want, _ := coverage(MenuBar(true))
	got, _ := coverage(decoded)
	if got != want {
		t.Errorf("编码前后不一致：%d 对 %d", got, want)
	}
}
