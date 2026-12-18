package tsnet

import (
	"errors"
	"fmt"
	"io"
	"net"
	"strconv"
	"sync"
)

// ListenForward publishes a local TCP service on the node's tailnet address.
//
// The app's HTTP API listens on 127.0.0.1 only (it is not a LAN service).
// Other tailnet devices reach it through this forwarder: connections to
// <node tailnet IP>:tailnetPort are accepted by tsnet's own listener and
// piped to 127.0.0.1:localPort.
//
// Returns "nodeIP:port" and replaces any previous forwarder.
func ListenForward(tailnetPort, localPort int) (string, error) {
	mu.Lock()
	s := srv
	mu.Unlock()
	if s == nil {
		return "", errors.New("tsnet: not started")
	}
	if tailnetPort <= 0 || tailnetPort > 65535 || localPort <= 0 || localPort > 65535 {
		return "", fmt.Errorf("tsnet: bad port %d -> %d", tailnetPort, localPort)
	}
	ip4, _ := s.TailscaleIPs()
	host := "tailnet"
	if ip4.IsValid() {
		host = ip4.String()
	}
	localAddr := net.JoinHostPort("127.0.0.1", strconv.Itoa(localPort))

	fwMu.Lock()
	var old net.Listener
	old, fwLn = fwLn, nil
	fwMu.Unlock()
	if old != nil {
		old.Close()
	}

	ln, err := s.Listen("tcp", ":"+strconv.Itoa(tailnetPort))
	if err != nil {
		return "", err
	}
	fwMu.Lock()
	fwLn = ln
	fwMu.Unlock()
	logf("[Net][TS] forward %s -> %s", net.JoinHostPort(host, strconv.Itoa(tailnetPort)), localAddr)

	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go forwardConn(c, localAddr)
		}
	}()

	return net.JoinHostPort(host, strconv.Itoa(tailnetPort)), nil
}

func forwardConn(c net.Conn, localAddr string) {
	defer c.Close()
	d, err := net.Dial("tcp", localAddr)
	if err != nil {
		return
	}
	defer d.Close()
	done := make(chan struct{})
	go func() {
		io.Copy(d, c)
		done <- struct{}{}
	}()
	io.Copy(c, d)
	c.Close()
	<-done
}

// StopListenForward closes the tailnet listener (if any).
func StopListenForward() {
	fwMu.Lock()
	ln := fwLn
	fwLn = nil
	fwMu.Unlock()
	if ln != nil {
		ln.Close()
		logf("[Net][TS] forward stopped")
	}
}

var (
	fwMu sync.Mutex
	fwLn net.Listener
)
