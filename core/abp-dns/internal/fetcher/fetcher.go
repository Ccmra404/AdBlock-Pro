// Package fetcher downloads remote filter subscriptions safely.
//
// The downloader is deliberately strict:
//
//   - only https:// URLs are accepted (plain http://127.0.0.1 is available as
//     an explicit test option), so file:// and other schemes cannot pull
//     arbitrary local files into the rule engine;
//   - every redirect target is validated again with the same policy;
//   - the default HTTP transport never uses a system proxy, because the module
//     redirects port 53 locally and runs with "--noproxy '*'" (a proxy lookup
//     could otherwise loop back into the resolver it is protecting);
//   - host names are resolved through explicit bootstrap IP servers instead of
//     net.DefaultResolver, because a root namespace without /etc/resolv.conf
//     would otherwise resolve 127.0.0.1 and deadlock against the local DNS
//     listener it is trying to protect;
//   - bodies are bounded by MaxSize and an oversized body is rejected before
//     anything reaches the cache directory;
//   - successful downloads are written atomically (temporary file + fsync +
//     rename), so a failed download keeps the previous cache intact.
package fetcher

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/bootstrap"
)

const (
	// MaxSize is the largest accepted subscription body (16 MiB).
	MaxSize int64 = 16 << 20
	// ConnectTimeout bounds dialing and the TLS handshake.
	ConnectTimeout = 10 * time.Second
	// Timeout bounds one complete download, headers and body included.
	Timeout = 30 * time.Second

	maxRedirects        = 5
	maxURLLength        = 2048
	maxTransientRetries = 1
	defaultRetryDelay   = 350 * time.Millisecond
	userAgent           = "abp-dns/0.1 (subscription fetcher)"
)

// Errors returned by the fetcher. Callers use errors.Is to map them onto
// control API responses.
var (
	ErrInvalidURL = errors.New("fetcher: invalid subscription URL")
	ErrTooLarge   = errors.New("fetcher: subscription exceeds the size limit")
)

// Options configures a Fetcher.
type Options struct {
	// Client replaces the hardened default HTTP client. Tests inject the
	// client of an httptest TLS server here.
	Client *http.Client
	// MaxSize overrides MaxSize (bytes).
	MaxSize int64
	// AllowLoopback permits http:// and loopback hosts. Tests only: the
	// production policy is https-only and refuses to talk to localhost, so a
	// subscription cannot address the local control API.
	AllowLoopback bool
	// Bootstrap lists the plain-IP DNS servers used to resolve subscription
	// host names. Empty selects 223.5.5.5:53 and 119.29.29.29:53. The system
	// resolver is never used: the module redirects port 53 to its own
	// listener, and a missing /etc/resolv.conf would otherwise make every
	// download resolve 127.0.0.1 and deadlock against it.
	Bootstrap []string
}

// Fetcher downloads subscriptions.
type Fetcher struct {
	client        *http.Client
	maxSize       int64
	allowLoopback bool
	retryDelay    time.Duration
}

// New builds a fetcher from opts.
func New(opts Options) *Fetcher {
	f := &Fetcher{maxSize: opts.MaxSize, allowLoopback: opts.AllowLoopback}
	if f.maxSize <= 0 {
		f.maxSize = MaxSize
	}

	base := opts.Client
	if base == nil {
		base = newClient(opts.Bootstrap, opts.AllowLoopback)
	}
	client := *base
	previous := client.CheckRedirect
	client.CheckRedirect = func(req *http.Request, via []*http.Request) error {
		if len(via) >= maxRedirects {
			return fmt.Errorf("%w: too many redirects", ErrInvalidURL)
		}
		if err := f.ValidateURL(req.URL.String()); err != nil {
			return err
		}
		if previous != nil {
			return previous(req, via)
		}
		return nil
	}
	f.client = &client
	return f
}

// Default returns a fetcher with the production policy.
func Default() *Fetcher {
	return New(Options{})
}

func newClient(servers []string, allowLoopback bool) *http.Client {
	resolver := bootstrap.New(servers, ConnectTimeout)
	dial := resolver.DialContext
	if !allowLoopback {
		guarded := dial
		dial = func(ctx context.Context, network, address string) (net.Conn, error) {
			conn, err := guarded(ctx, network, address)
			if err != nil {
				return nil, err
			}
			// A hijacked bootstrap answer must not turn a subscription
			// download into a request against the local control API.
			if addr, ok := conn.RemoteAddr().(*net.TCPAddr); ok && addr.IP.IsLoopback() {
				_ = conn.Close()
				return nil, errors.New("fetcher: subscription host resolved to a loopback address")
			}
			return conn, nil
		}
	}
	tr := &http.Transport{
		// Proxy stays nil on purpose: the module redirects port 53 and runs
		// with --noproxy '*', so honoring a system proxy could send the
		// download back into the local filtering resolver.
		Proxy:                 nil,
		DialContext:           dial,
		TLSHandshakeTimeout:   ConnectTimeout,
		ResponseHeaderTimeout: Timeout,
		ExpectContinueTimeout: time.Second,
		MaxIdleConns:          4,
		IdleConnTimeout:       30 * time.Second,
		DisableKeepAlives:     true,
	}
	return &http.Client{
		Transport: tr,
		Timeout:   Timeout,
	}
}

// ValidateURL reports whether rawURL may be downloaded with this fetcher.
func (f *Fetcher) ValidateURL(rawURL string) error {
	if rawURL == "" || len(rawURL) > maxURLLength {
		return fmt.Errorf("%w: empty or longer than %d characters", ErrInvalidURL, maxURLLength)
	}
	if strings.ContainsAny(rawURL, " \t\r\n\x00") {
		return fmt.Errorf("%w: contains whitespace or control characters", ErrInvalidURL)
	}
	u, err := url.Parse(rawURL)
	if err != nil {
		return fmt.Errorf("%w: %v", ErrInvalidURL, err)
	}
	if u.Opaque != "" || u.Hostname() == "" {
		return fmt.Errorf("%w: missing host", ErrInvalidURL)
	}
	if u.User != nil {
		return fmt.Errorf("%w: credentials in the URL are not allowed", ErrInvalidURL)
	}

	switch strings.ToLower(u.Scheme) {
	case "https":
	case "http":
		if !f.allowLoopback || !isLoopbackHost(u.Hostname()) {
			return fmt.Errorf("%w: scheme %q is not allowed, https is required", ErrInvalidURL, u.Scheme)
		}
	default:
		return fmt.Errorf("%w: scheme %q is not supported", ErrInvalidURL, u.Scheme)
	}
	if !f.allowLoopback && isLoopbackHost(u.Hostname()) {
		return fmt.Errorf("%w: loopback subscription hosts are not allowed", ErrInvalidURL)
	}
	return nil
}

func isLoopbackHost(host string) bool {
	h := strings.TrimSuffix(strings.ToLower(host), ".")
	if h == "localhost" {
		return true
	}
	if addr, err := netip.ParseAddr(h); err == nil {
		return addr.Unmap().IsLoopback()
	}
	return false
}

// Validators holds HTTP conditional-request validators captured from an
// earlier download of the same subscription URL.
type Validators struct {
	ETag         string
	LastModified string
}

// DownloadResult summarizes one DownloadConditional call.
type DownloadResult struct {
	Bytes        int64
	NotModified  bool
	ETag         string
	LastModified string
}

func hasReusableCacheFile(dest string) bool {
	info, err := os.Stat(dest)
	return err == nil && !info.IsDir() && info.Size() > 0
}

// Download fetches rawURL and stores its body at dest. The write is atomic:
// on any error dest keeps its previous content.
func (f *Fetcher) Download(ctx context.Context, rawURL, dest string) (int64, error) {
	res, err := f.DownloadConditional(ctx, rawURL, dest, Validators{})
	return res.Bytes, err
}

// DownloadConditional fetches rawURL into dest while honoring HTTP ETag /
// Last-Modified validators when dest already holds a non-empty cache file.
// When the server answers 304 Not Modified, dest is left untouched and
// DownloadResult.NotModified is true. Transient transport errors and 429/502/
// 503/504 mirror hiccups are retried once after a short backoff.
func (f *Fetcher) DownloadConditional(ctx context.Context, rawURL, dest string, validators Validators) (DownloadResult, error) {
	if err := f.ValidateURL(rawURL); err != nil {
		return DownloadResult{}, err
	}
	if dest == "" {
		return DownloadResult{}, errors.New("fetcher: empty destination path")
	}

	ctx, cancel := context.WithTimeout(ctx, Timeout)
	defer cancel()

	etag := strings.TrimSpace(validators.ETag)
	lastMod := strings.TrimSpace(validators.LastModified)
	delay := f.retryDelay
	if delay <= 0 {
		delay = defaultRetryDelay
	}

	var lastErr error
	for attempt := 0; attempt <= maxTransientRetries; attempt++ {
		if attempt > 0 {
			timer := time.NewTimer(delay)
			select {
			case <-timer.C:
			case <-ctx.Done():
				timer.Stop()
				return DownloadResult{}, lastErr
			}
		}
		res, retryable, err := f.downloadOnce(ctx, rawURL, dest, etag, lastMod)
		if err == nil {
			return res, nil
		}
		lastErr = err
		if !retryable || ctx.Err() != nil {
			return DownloadResult{}, err
		}
	}
	return DownloadResult{}, lastErr
}

func isTransientStatus(code int) bool {
	switch code {
	case http.StatusTooManyRequests, http.StatusBadGateway, http.StatusServiceUnavailable, http.StatusGatewayTimeout:
		return true
	default:
		return false
	}
}

func isRetryableTransportErr(err error) bool {
	if err == nil || errors.Is(err, ErrInvalidURL) || errors.Is(err, ErrTooLarge) || errors.Is(err, context.Canceled) {
		return false
	}
	// Never retry SSRF/loopback refusal or redirect-limit errors.
	msg := err.Error()
	if strings.Contains(msg, "refusing to dial loopback") || strings.Contains(msg, "too many redirects") {
		return false
	}
	return true
}

func (f *Fetcher) downloadOnce(ctx context.Context, rawURL, dest, etag, lastMod string) (DownloadResult, bool, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return DownloadResult{}, false, fmt.Errorf("fetcher: build request: %w", err)
	}
	req.Header.Set("User-Agent", userAgent)
	req.Header.Set("Accept", "text/plain, */*")

	if (etag != "" || lastMod != "") && hasReusableCacheFile(dest) {
		if etag != "" {
			req.Header.Set("If-None-Match", etag)
		}
		if lastMod != "" {
			req.Header.Set("If-Modified-Since", lastMod)
		}
	}

	resp, err := f.client.Do(req)
	if err != nil {
		return DownloadResult{}, isRetryableTransportErr(err), fmt.Errorf("fetcher: download %s: %w", rawURL, err)
	}
	defer resp.Body.Close()

	respETag := strings.TrimSpace(resp.Header.Get("ETag"))
	respLastMod := strings.TrimSpace(resp.Header.Get("Last-Modified"))

	if resp.StatusCode == http.StatusNotModified {
		if !hasReusableCacheFile(dest) {
			return DownloadResult{}, false, fmt.Errorf("fetcher: download %s: unexpected 304 without local cache", rawURL)
		}
		if respETag == "" {
			respETag = etag
		}
		if respLastMod == "" {
			respLastMod = lastMod
		}
		return DownloadResult{
			NotModified:  true,
			ETag:         respETag,
			LastModified: respLastMod,
		}, false, nil
	}

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return DownloadResult{}, isTransientStatus(resp.StatusCode), fmt.Errorf("fetcher: download %s: unexpected status %s", rawURL, resp.Status)
	}
	if resp.ContentLength > f.maxSize {
		return DownloadResult{}, false, fmt.Errorf("%w: %s announced %d bytes (limit %d)", ErrTooLarge, rawURL, resp.ContentLength, f.maxSize)
	}

	dir := filepath.Dir(dest)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return DownloadResult{}, false, fmt.Errorf("fetcher: create cache directory: %w", err)
	}
	tmp, err := os.CreateTemp(dir, ".abp-dns-fetch-*")
	if err != nil {
		return DownloadResult{}, false, fmt.Errorf("fetcher: create temporary file: %w", err)
	}
	tmpName := tmp.Name()
	defer os.Remove(tmpName)

	if err := tmp.Chmod(0o600); err != nil {
		tmp.Close()
		return DownloadResult{}, false, fmt.Errorf("fetcher: chmod temporary file: %w", err)
	}
	n, err := io.Copy(tmp, io.LimitReader(resp.Body, f.maxSize+1))
	if err != nil {
		tmp.Close()
		return DownloadResult{}, isRetryableTransportErr(err), fmt.Errorf("fetcher: download %s: %w", rawURL, err)
	}
	if n > f.maxSize {
		tmp.Close()
		return DownloadResult{}, false, fmt.Errorf("%w: %s is larger than %d bytes", ErrTooLarge, rawURL, f.maxSize)
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		return DownloadResult{}, false, fmt.Errorf("fetcher: sync temporary file: %w", err)
	}
	if err := tmp.Close(); err != nil {
		return DownloadResult{}, false, fmt.Errorf("fetcher: close temporary file: %w", err)
	}
	if err := os.Rename(tmpName, dest); err != nil {
		return DownloadResult{}, false, fmt.Errorf("fetcher: replace %s: %w", dest, err)
	}
	// Persist the rename itself; a crash right after this call must not lose
	// the cache file. Failures here are not fatal for the download.
	if d, err := os.Open(dir); err == nil {
		_ = d.Sync()
		_ = d.Close()
	}
	return DownloadResult{
		Bytes:        n,
		NotModified:  false,
		ETag:         respETag,
		LastModified: respLastMod,
	}, false, nil
}
