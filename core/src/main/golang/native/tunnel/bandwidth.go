package tunnel

import (
	"context"
	"encoding/json"
	"io"
	"net"
	"net/url"
	"time"

	"github.com/metacubex/http"
	"github.com/metacubex/mihomo/component/ca"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel"
)

const (
	// 默认下载流量上限：2 MiB。
	defaultBandwidthLimitBytes int64 = 2 << 20
	// 默认测速目标：Cloudflare 的下载测速端点。
	// 注意：bytes 参数不能超过约 50MB，否则端点返回 403；这里直接用 2MB，与下载上限一致。
	defaultBandwidthTestURL = "https://speed.cloudflare.com/__down?bytes=2097152"
	// 硬超时：15 秒，防止慢节点或假活节点卡死。
	defaultBandwidthTimeout = 15 * time.Second
)

// BandwidthResult 是带宽测速结果，以 JSON 形式返回给 Kotlin 层。
type BandwidthResult struct {
	Node     string  `json:"node"`
	Bytes    int64   `json:"bytes"`
	ElapsedMs int64  `json:"elapsedMs"`
	Bps      float64 `json:"bps"`
	Error    string  `json:"error,omitempty"`
}

func bandwidthResultJSON(r *BandwidthResult) string {
	b, err := json.Marshal(r)
	if err != nil {
		return `{"error":"marshal result failed"}`
	}
	return string(b)
}

// BandwidthTest 对当前选中的节点做一次下载测速。
// name 可以是组名（走组内当前选中的节点）或具体节点名。
// limitBytes <= 0 时使用默认值 2MiB。
func BandwidthTest(name string, limitBytes int64) *BandwidthResult {
	result := &BandwidthResult{Node: name}

	if limitBytes <= 0 {
		limitBytes = defaultBandwidthLimitBytes
	}

	p := tunnel.Proxies()[name]
	if p == nil {
		result.Error = "proxy not found: " + name
		return result
	}

	u, err := url.Parse(defaultBandwidthTestURL)
	if err != nil {
		result.Error = "invalid test url: " + err.Error()
		return result
	}

	port := u.Port()
	if port == "" {
		switch u.Scheme {
		case "https":
			port = "443"
		case "http":
			port = "80"
		default:
			result.Error = "unsupported scheme: " + u.Scheme
			return result
		}
	}

	metadata := &C.Metadata{
		NetWork: C.TCP,
		Type:    C.HTTP,
		Host:    u.Hostname(),
	}
	if err := metadata.SetRemoteAddress(net.JoinHostPort(u.Hostname(), port)); err != nil {
		result.Error = "invalid target address: " + err.Error()
		return result
	}

	ctx, cancel := context.WithTimeout(context.Background(), defaultBandwidthTimeout)
	defer cancel()

	conn, err := p.DialContext(ctx, metadata)
	if err != nil {
		result.Error = "dial failed: " + err.Error()
		return result
	}
	defer conn.Close()

	tlsConfig, err := ca.GetTLSConfig(ca.Option{})
	if err != nil {
		result.Error = "tls config failed: " + err.Error()
		return result
	}

	transport := &http.Transport{
		DialContext: func(context.Context, string, string) (net.Conn, error) {
			return conn, nil
		},
		TLSClientConfig:     tlsConfig,
		TLSHandshakeTimeout: 10 * time.Second,
		DisableKeepAlives:   true,
	}

	client := &http.Client{
		Timeout:   defaultBandwidthTimeout,
		Transport: transport,
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}
	defer client.CloseIdleConnections()

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, defaultBandwidthTestURL, nil)
	if err != nil {
		result.Error = "build request failed: " + err.Error()
		return result
	}

	start := time.Now()
	resp, err := client.Do(req)
	if err != nil {
		result.Error = "request failed: " + err.Error()
		return result
	}
	defer resp.Body.Close()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		result.Error = "http status: " + resp.Status
		return result
	}

	written, copyErr := io.Copy(io.Discard, io.LimitReader(resp.Body, limitBytes))
	elapsed := time.Since(start)

	result.Bytes = written
	result.ElapsedMs = elapsed.Milliseconds()
	if elapsed > 0 {
		result.Bps = float64(written) / elapsed.Seconds()
	}

	// io.EOF / io.ErrUnexpectedEOF 表示源提前结束，只要读到数据就算部分成功。
	if copyErr != nil && copyErr != io.EOF && written == 0 {
		result.Error = "read failed: " + copyErr.Error()
	}

	return result
}
