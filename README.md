<p align="center"><img src="design/logo/icon-1024.png" width="128" alt="掌驭"></p>

<h1 align="center">掌驭 Palmo</h1>

<p align="center">一部手机，就是你的鼠标和触控板。</p>

把安卓手机当成 Mac 的鼠标和触控板用。两种输入方式，两种连接方式，可以任意组合：

| | 说明 |
| --- | --- |
| 触摸板模式 | 手机屏幕就是一块触控板：移动、点击、拖拽、双指滚动、右键、中键 |
| 标准鼠标模式 | 像真鼠标一样在桌面上推动手机，屏幕上是左键、滚轮、右键 |
| 数据线连接 | 走 USB 调试通道，Mac 上运行一个菜单栏小程序「掌驭」助手。延迟最低，滚动最顺滑 |
| 蓝牙连接 | 手机直接充当一只蓝牙鼠标，Mac 上什么都不用装 |

电脑端目前只支持 macOS。

## 安装

在 [Releases](https://github.com/zhjx922/Palmo/releases) 下载：

- `palmo-<版本>.apk`：手机端，要求 Android 9 以上。传到手机上点开安装，或者 `adb install -r palmo-<版本>.apk`。
- `Palmo-<版本>-mac.zip`：Mac 助手，只有数据线连接需要它，要求 macOS 11 以上。解压后把 `Palmo.app` 拖进「应用程序」。

助手没有经过苹果公证。第一次打开时 macOS 会拦下，去「系统设置 → 隐私与安全性」，在下面找到 Palmo 点「仍要打开」。每装一个新版本，要在「辅助功能」里把旧的 Palmo 删掉再重新允许一次。

## 连接

手机 App 左上角显示连接状态，点一下打开「连接电脑」页，里面有同样的步骤。

### 数据线

1. 在手机的「开发者选项」里打开「USB 调试」。
2. 用数据线把手机接到 Mac，手机上弹出「允许 USB 调试吗」时点允许。
3. 在 Mac 上打开「掌驭」助手（`Palmo.app`）。第一次运行要在「系统设置 → 隐私与安全性 → 辅助功能」里允许它，授权后不用重启。
4. 打开手机上的「掌驭」。左上角变成「数据线 · 电脑名」就可以用了。

Mac 上需要装有 adb（`brew install android-platform-tools`，或者 Android Studio 自带的）。助手会依次在 `/opt/homebrew/bin`、`~/Library/Android/sdk/platform-tools`、`$ANDROID_HOME/platform-tools` 和 `PATH` 里找它。

为什么数据线模式需要电脑端程序：没有 root 的安卓手机没法把自己伪装成 USB 鼠标，这是系统限制。所以事件走 adb 通道传到电脑，由助手变成鼠标动作。App 因此不需要任何网络权限。

### 蓝牙

1. 在「连接电脑」页打开「蓝牙模式」，允许「附近的设备」权限。
2. 点「让电脑搜到这台手机」。
3. 在 Mac 上打开「系统设置 → 蓝牙」，在「附近的设备」里找到这台手机，点「连接」，两边各确认一次配对。

以后只要 App 开着，就会自动连回上次那台 Mac；也可以在「已配对的电脑」里点「连接」。

- 如果这台 Mac 以前就和手机配对过，它可能还记着手机「不是鼠标」。先在两边把对方删掉（Mac 上是「忽略此设备」，手机上是「取消配对」），再重新配对。
- 系统只允许前台应用充当蓝牙鼠标，App 退到后台时连接会断开，回来后自动重连。
- 蓝牙模式下，指针速度、加速和滚动方向跟随 Mac 上「鼠标」的设置；滚动是一格一格的，不如数据线顺滑。滚动方向反了的话，改 App 设置里的「自然滚动」。
- 数据线和蓝牙同时连着的时候走数据线。

## 使用

### 触摸板模式

| 手势 | 动作 |
| --- | --- |
| 单指滑动 | 移动光标 |
| 单指轻点 | 左键单击，连点两次是双击 |
| 轻点后立刻按住再滑动 | 按住左键拖拽 |
| 双指轻点 | 右键 |
| 双指滑动 | 滚动，纵向横向都可以，松手后有惯性 |
| 三指轻点 | 中键 |
| 三指按住滑动 | 按住左键拖拽（三指拖移）：选中文字、拖动窗口。手指抬起后 0.3 秒内三指放回可以接着拖，轻点一下立即松开 |

触摸板画成深空灰的 Mac 触控板。手指落下的地方有光点，点击时有一圈涟漪（单击白色、右键蓝色、中键紫色），三指拖移时板子边缘亮一圈蓝光，表示左键正按着。点击、开始和结束拖移、开始滚动时手机会震一下。

### 标准鼠标模式

手机竖着平放在桌面上，顶部朝前。屏幕上半部分是左键、滚轮条、右键，下半部分是握持区，手掌搭在上面不会触发任何东西。按住左键推手机就是拖拽；滚轮条上下滑是滚动，轻点是中键。

进入这个模式后先静置约半秒做校准，拿起来再放回桌面会自动重新校准。拿起来的时候光标不动，相当于真鼠标抬起来重新摆位置。

**这个模式是实验性的。** 手机没有鼠标的光学定位传感器，位移全靠加速度计和陀螺仪推算：快速、干脆的推动跟得比较准，很慢或者匀速的移动会少算甚至算不出来。精细操作请用触摸板模式。位移算法用真机录制的推动、拿起和放回数据调过参数，见[调参](#标准鼠标模式的调参)。

### 皮肤

标准鼠标模式有四款皮肤：曜石黑（默认）、银白、深空灰、电竞霓虹，在设置的「外观」里切换。按键和滚轮画成立体的：按下时键面下沉；滚轮是嵌在凹槽里的圆柱，滚动时上面的棱跟着转。电竞霓虹的按键按下时边缘发光。

### 设置

指针速度、轻点点击、轻点后拖拽、三指拖移（触摸板）；鼠标皮肤；灵敏度、左手模式（标准鼠标）；滚动速度、自然滚动；震动反馈；录制传感器数据（调试用）。

## Mac 助手

菜单栏上的鼠标图标：实心表示连着手机，空心表示没连。菜单里有连接状态、「登录时自动启动」、「插上手机时自动打开手机上的 App」（默认关）、「查看日志」和「退出」。

菜单栏图标太多时，系统会把放不下的图标藏起来（带刘海的屏幕上很常见）。这时**再打开一次 `Palmo.app`**，会弹出一个状态窗口，里面有同样的选项和退出按钮。

- 日志：`~/Library/Logs/Palmo/palmo.log`
- 设置：`~/Library/Application Support/Palmo/config.json`（用过改名前的版本的话，原来的设置会自动搬过来）
- 同一时间只能运行一个助手。手机 App 一次只接受一个助手，两个同时运行会互相把对方挤掉。

也可以在终端里直接运行可执行文件：

```
palmo  [选项]                 运行助手，直到按 Ctrl-C
palmo  cursor                 输出光标当前位置 "x y"（单位 pt）
palmo  version                输出版本号
palmo  login-item [on|off]    查看或设置登录时自动启动（要用 .app 里的可执行文件运行）

  -dry-run          只打印收到的事件，不移动光标，不需要「辅助功能」权限
  -v                输出调试日志
  -serial 序列号     只连接这一台手机
  -wheel-lines N    滚轮每格滚动的行数（默认 3）
  -adb 路径          adb 可执行文件的位置
  -menubar          常驻菜单栏（从 Palmo.app 启动时默认如此）
```

## 目录结构

```
android/      手机 App（Kotlin + Compose，包名 io.github.zhjx922.palmo，最低 Android 9）
  app/src/main/java/io/github/zhjx922/palmo/
    core/       指针动作的定义、震动
    link/       链路：数据线（AdbLink、Protocol）、蓝牙（BluetoothHidLink、HidReport）、链路选择
    touchpad/   触摸板手势引擎、指针加速、滚动惯性、触控板外观
    mouse/      标准鼠标模式：按键界面和皮肤、惯性追踪算法、传感器读取和录制
    settings/   设置项
    ui/         主界面、设置页、连接页
desktop/      Mac 助手（Go）
  cmd/palmo/          主程序
  internal/adb/       adb 服务的客户端
  internal/proto/     帧编解码
  internal/session/   握手、心跳、自动重连
  internal/inject/    把动作注入成系统鼠标事件（CoreGraphics）
  internal/tray/      菜单栏和状态窗口
  internal/loginitem/ 登录时自动启动
  internal/config/    助手自己的设置
  internal/icon/      用代码画的菜单栏图标
  scripts/build-app.sh  打包并签名 Palmo.app
design/logo/          图标和标志的源文件（SVG）和导出的图片
protocol/vectors.json   两端共用的协议测试向量
scripts/make-dist.sh    生成 dist/ 下的安装包
```

## 从源码构建

需要 JDK 17 以上和 Android SDK（手机端）、Go 1.27 和 Xcode 命令行工具（Mac 助手）。

```sh
# 手机端
cd android
./gradlew :app:testDebugUnitTest      # 单元测试
./gradlew :app:assembleDebug          # 产物：app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease        # 发版包，签名见下

# Mac 助手
cd desktop
go test ./...
scripts/build-app.sh                  # 产物：build/Palmo.app

# 两个一起打包到 dist/（发版用）
scripts/make-dist.sh
```

发版的 APK 用 `android/keystore.properties` 里指定的密钥签名，这个文件和密钥库都不进 git，格式是：

```properties
storeFile=/绝对路径/palmo-release.jks
storePassword=…
keyAlias=palmo
keyPassword=…
```

没有这个文件时 `assembleRelease` 产出未签名的包，`make-dist.sh` 直接停下。以后的版本必须用同一个密钥签名，手机上才能覆盖安装。

`build-app.sh` 默认用钥匙串里第一张代码签名证书给 `.app` 签名（`make-dist.sh` 打的发版包则默认临时签名，不带个人证书），也可以用 `SIGN_IDENTITY` 指定。签名决定了 macOS 是否认为「还是同一个程序」：用同一张证书，重新编译后「辅助功能」的授权依然有效；没有证书时退回临时签名，每次编译后都要重新授权。

## 调试

**不动光标地看事件。** 先退出菜单栏里的助手，再运行：

```sh
desktop/build/palmo -dry-run -v
adb shell input swipe 300 1500 900 1500 300    # 在手机上模拟一次向右滑动，日志里应当出现 dx 为正的 MOVE
```

**用 adb 控制调试版 App。** 只有调试版认这些参数：

```sh
adb shell am start -n io.github.zhjx922.palmo/.MainActivity --es cmd mode_mouse
# cmd 可以是 mode_mouse、mode_touchpad、record_on、record_off、bt_on、bt_off，
# 以及 skin_OBSIDIAN、skin_SILVER、skin_SPACE_GRAY、skin_NEON
```

### 标准鼠标模式的调参

位移算法（`DeskMotionTracker`）是纯 Kotlin 写的，输入传感器采样，输出位移，所以可以把真机上录到的数据放进单元测试里反复回放。

1. 设置 → 调试 → 打开「录制传感器数据」。
2. 进入标准鼠标模式，做想要分析的动作。每次进入这个模式生成一个文件，离开时结束。
3. 把文件拉到电脑上：`adb pull /sdcard/Android/data/io.github.zhjx922.palmo/files/recordings/`
4. 压缩后放到 `android/app/src/test/resources/imu/`，仿照 `DeskMotionTrackerTest` 里 `recordedPushesAndLifts` 的写法用 `ImuReplay` 回放。

文件是 CSV：`A,时间戳(纳秒),x,y,z` 是加速度计，`G,…` 是陀螺仪，`E,时间戳,事件名` 是按键和震动事件。

值得录的动作：手搭在手机上不动、快速推动、慢速推动、匀速慢慢滑、拿起来再放回去（包括在空中停一会儿）、单击、按住左键拖拽。

## 通信协议（数据线模式）

手机 App 监听本地 socket `localabstract:palmo`，只接受来自 adb 的连接。助手通过本机的 adb 服务直接连到它，不创建端口转发。

帧格式是 `[长度 u8][类型 u8][负载]`，长度是它后面的字节数（类型加负载），多字节整数用小端。

| 类型 | 方向 | 负载 |
| --- | --- | --- |
| `0x01` HELLO | 双向，连上后各发一次 | 协议版本 u8（现在是 1）、端类型 u8（1 手机、2 电脑）、名称 UTF-8（最多 64 字节） |
| `0x02` PING | 电脑到手机，每秒一次 | 序号 u32 |
| `0x03` PONG | 手机到电脑 | 原样返回的序号 u32 |
| `0x10` MOVE | 手机到电脑 | dx i16、dy i16，单位 1/16 pt，向右、向下为正 |
| `0x11` BUTTON | 手机到电脑 | 按键 u8（0 左、1 右、2 中）、是否按下 u8 |
| `0x12` SCROLL | 手机到电脑 | dx i16、dy i16、标志 u8。表示内容的位移，向右、向下为正；标志 bit0 为 0 时单位是 1/16 pt，为 1 时是滚轮的整格数 |

连上后 2 秒内收不到对方的 HELLO、或者 3 秒收不到心跳应答，就断开重连。不认识的帧类型直接跳过，认识的类型长度不对则断开。连接断开时助手会松开所有还按着的键。

两端各有一份编解码实现，单元测试都读 `protocol/vectors.json`，改协议时先改这个文件。
