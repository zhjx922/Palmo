// Package adbtest 提供一个假的 adb 服务，供测试使用。
//
// 它只实现本项目用到的三个请求：host:track-devices、host:transport:<序列号>，
// 以及随后在同一条连接上发来的设备侧服务名。
package adbtest

import (
	"fmt"
	"io"
	"net"
	"strconv"
	"strings"
	"sync"
)

// Handler 处理一条已经打开的设备侧数据流。函数返回后连接被关闭。
type Handler func(serial string, conn net.Conn)

// Server 是监听在随机本地端口上的假 adb 服务。
type Server struct {
	ln net.Listener
	wg sync.WaitGroup

	mu       sync.Mutex
	closed   bool
	devices  string // 当前设备列表负载，如 "0123abcd\tdevice\n"
	trackers map[net.Conn]chan string
	services map[string]Handler
	conns    map[net.Conn]struct{}
	opens    []string
}

// NewServer 启动假服务。用完调用 Close。
func NewServer() (*Server, error) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	s := &Server{
		ln:       ln,
		trackers: map[net.Conn]chan string{},
		services: map[string]Handler{},
		conns:    map[net.Conn]struct{}{},
	}
	s.wg.Add(1)
	go s.acceptLoop()
	return s, nil
}

// Addr 返回监听地址，填到 adb.Client.Addr。
func (s *Server) Addr() string { return s.ln.Addr().String() }

// SetDevices 更新设备列表并推送给所有 track-devices 连接。
// payload 的格式是每行 "序列号\t状态\n"，空串表示没有设备。
func (s *Server) SetDevices(payload string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.devices = payload
	for _, ch := range s.trackers {
		ch <- payload
	}
}

// Handle 注册设备侧服务（如 "localabstract:palmo"）的处理函数。
// h 为 nil 时取消注册，此后打开该服务会得到 FAIL closed，相当于手机上的 App 没在运行。
func (s *Server) Handle(service string, h Handler) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if h == nil {
		delete(s.services, service)
		return
	}
	s.services[service] = h
}

// Opens 返回到目前为止收到的打开请求，每项是 "序列号 服务名"。
func (s *Server) Opens() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]string(nil), s.opens...)
}

// Trackers 返回当前 track-devices 连接数。
func (s *Server) Trackers() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.trackers)
}

// DropConnections 关闭所有现有连接但继续监听，模拟 adb 服务被重启。
func (s *Server) DropConnections() {
	s.mu.Lock()
	defer s.mu.Unlock()
	for c := range s.conns {
		c.Close()
	}
}

// Close 停止监听并关闭所有连接，等所有处理协程退出后返回。
func (s *Server) Close() {
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		return
	}
	s.closed = true
	s.ln.Close()
	for c := range s.conns {
		c.Close()
	}
	s.mu.Unlock()
	s.wg.Wait()
}

func (s *Server) acceptLoop() {
	defer s.wg.Done()
	for {
		conn, err := s.ln.Accept()
		if err != nil {
			return
		}
		s.mu.Lock()
		if s.closed {
			s.mu.Unlock()
			conn.Close()
			return
		}
		s.conns[conn] = struct{}{}
		s.wg.Add(1)
		s.mu.Unlock()
		go func() {
			defer s.wg.Done()
			defer func() {
				conn.Close()
				s.mu.Lock()
				delete(s.conns, conn)
				s.mu.Unlock()
			}()
			s.serve(conn)
		}()
	}
}

func (s *Server) serve(conn net.Conn) {
	req, err := readRequest(conn)
	if err != nil {
		return
	}
	switch {
	case req == "host:track-devices":
		s.track(conn)
	case strings.HasPrefix(req, "host:transport:"):
		s.transport(conn, strings.TrimPrefix(req, "host:transport:"))
	default:
		fail(conn, "unknown host service")
	}
}

func (s *Server) track(conn net.Conn) {
	ch := make(chan string, 64)
	s.mu.Lock()
	s.trackers[conn] = ch
	ch <- s.devices // 和真实 adb 一样，连上后立刻给一份当前列表
	s.mu.Unlock()
	defer func() {
		s.mu.Lock()
		delete(s.trackers, conn)
		s.mu.Unlock()
	}()

	if _, err := io.WriteString(conn, "OKAY"); err != nil {
		return
	}
	// 客户端不会再发数据；读到错误就说明连接断了。
	gone := make(chan struct{})
	go func() {
		io.Copy(io.Discard, conn)
		close(gone)
	}()
	for {
		select {
		case <-gone:
			return
		case payload := <-ch:
			if _, err := fmt.Fprintf(conn, "%04x%s", len(payload), payload); err != nil {
				return
			}
		}
	}
}

func (s *Server) transport(conn net.Conn, serial string) {
	s.mu.Lock()
	known := false
	for line := range strings.Lines(s.devices) {
		if name, _, ok := strings.Cut(line, "\t"); ok && name == serial {
			known = true
		}
	}
	s.mu.Unlock()
	if !known {
		fail(conn, "device '"+serial+"' not found")
		return
	}
	if _, err := io.WriteString(conn, "OKAY"); err != nil {
		return
	}
	service, err := readRequest(conn)
	if err != nil {
		return
	}
	s.mu.Lock()
	s.opens = append(s.opens, serial+" "+service)
	h := s.services[service]
	s.mu.Unlock()
	if h == nil {
		fail(conn, "closed")
		return
	}
	if _, err := io.WriteString(conn, "OKAY"); err != nil {
		return
	}
	h(serial, conn)
}

func readRequest(conn net.Conn) (string, error) {
	var hdr [4]byte
	if _, err := io.ReadFull(conn, hdr[:]); err != nil {
		return "", err
	}
	n, err := strconv.ParseUint(string(hdr[:]), 16, 16)
	if err != nil {
		return "", err
	}
	buf := make([]byte, n)
	if _, err := io.ReadFull(conn, buf); err != nil {
		return "", err
	}
	return string(buf), nil
}

func fail(conn net.Conn, msg string) {
	fmt.Fprintf(conn, "FAIL%04x%s", len(msg), msg)
}
