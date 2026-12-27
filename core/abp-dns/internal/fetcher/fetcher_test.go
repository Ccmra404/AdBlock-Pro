package fetcher

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func newTestFetcher(t *testing.T, opts func(*Options)) *Fetcher {
	t.Helper()
	o := Options{AllowLoopback: true}
	if opts != nil {
		opts(&o)
	}
	return New(o)
}

// newTLSServer starts an https test server that reuses the fetcher client of
// the returned fetcher, so both sides trust each other.
func newTLSServer(t *testing.T, h http.Handler) (*httptest.Server, *Fetcher) {
	t.Helper()
	ts := httptest.NewTLSServer(h)
	t.Cleanup(ts.Close)
	f := newTestFetcher(t, func(o *Options) { o.Client = ts.Client() })
	return ts, f
}

func assertNoTempFiles(t *testing.T, dir string) {
	t.Helper()
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatalf("read dir: %v", err)
	}
	for _, entry := range entries {
		if strings.HasPrefix(entry.Name(), ".abp-dns-fetch-") {
			t.Fatalf("temporary file left behind: %s", entry.Name())
		}
	}
}

func TestValidateURL(t *testing.T) {
	strict := Default()
	loopback := New(Options{AllowLoopback: true})

	for _, raw := range []string{
		"https://example.com/list.txt",
		"https://example.com",
		"https://sub.example.com:8443/rules/ads.txt?token=1",
	} {
		if err := strict.ValidateURL(raw); err != nil {
			t.Errorf("strict rejected %q: %v", raw, err)
		}
	}
	for _, raw := range []string{
		"",
		"file:///etc/passwd",
		"ftp://example.com/list.txt",
		"http://example.com/list.txt",
		"https://",
		"https:///path",
		"https://user:pass@example.com/list.txt",
		"https://example.com/a b.txt",
		"https://localhost/list.txt",
		"https://127.0.0.1/list.txt",
		"https://[::1]/list.txt",
		"data:text/plain,hello",
		"gopher://example.com/1",
		"//example.com/list.txt",
	} {
		if err := strict.ValidateURL(raw); err == nil {
			t.Errorf("strict accepted %q", raw)
		} else if !errors.Is(err, ErrInvalidURL) {
			t.Errorf("strict error for %q = %v, want ErrInvalidURL", raw, err)
		}
	}

	// The test option only relaxes plain http for loopback hosts.
	if err := loopback.ValidateURL("http://127.0.0.1:8080/list.txt"); err != nil {
		t.Errorf("loopback rejected http://127.0.0.1: %v", err)
	}
	if err := loopback.ValidateURL("http://example.com/list.txt"); err == nil {
		t.Error("loopback option accepted a plain http remote host")
	}
}

func TestDefaultClientIsHardened(t *testing.T) {
	f := Default()
	if f.client.Timeout != Timeout {
		t.Fatalf("client timeout = %v, want %v", f.client.Timeout, Timeout)
	}
	tr, ok := f.client.Transport.(*http.Transport)
	if !ok {
		t.Fatalf("transport = %T, want *http.Transport", f.client.Transport)
	}
	if tr.Proxy != nil {
		t.Fatal("system proxy must not be used")
	}
	if tr.DialContext == nil || tr.TLSHandshakeTimeout != ConnectTimeout {
		t.Fatalf("dial/tls timeouts not configured: %+v", tr)
	}
}

func TestDownloadWritesAtomically(t *testing.T) {
	const body = "! list\n||ads.example^\n"
	ts, f := newTLSServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if got := r.Header.Get("User-Agent"); !strings.HasPrefix(got, "abp-dns/") {
			t.Errorf("user agent = %q", got)
		}
		w.Header().Set("Content-Type", "text/plain")
		fmt.Fprint(w, body)
	}))

	dir := t.TempDir()
	dest := filepath.Join(dir, "nested", "filter-1.txt")
	n, err := f.Download(context.Background(), ts.URL+"/list.txt", dest)
	if err != nil {
		t.Fatalf("download: %v", err)
	}
	if n != int64(len(body)) {
		t.Fatalf("bytes = %d, want %d", n, len(body))
	}
	raw, err := os.ReadFile(dest)
	if err != nil {
		t.Fatal(err)
	}
	if string(raw) != body {
		t.Fatalf("cache content = %q", raw)
	}
	info, err := os.Stat(dest)
	if err != nil {
		t.Fatal(err)
	}
	if perm := info.Mode().Perm(); perm != 0o600 {
		t.Fatalf("cache mode = %o, want 600", perm)
	}
	assertNoTempFiles(t, filepath.Dir(dest))
}

func TestDownloadNon2xxKeepsOldCache(t *testing.T) {
	ts, f := newTLSServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "boom", http.StatusInternalServerError)
	}))

	dir := t.TempDir()
	dest := filepath.Join(dir, "filter-7.txt")
	const old = "||old.example^\n"
	if err := os.WriteFile(dest, []byte(old), 0o600); err != nil {
		t.Fatal(err)
	}

	if _, err := f.Download(context.Background(), ts.URL+"/list.txt", dest); err == nil {
		t.Fatal("500 response accepted")
	} else if !strings.Contains(err.Error(), "500") {
		t.Fatalf("error = %v, want status in message", err)
	}
	raw, err := os.ReadFile(dest)
	if err != nil {
		t.Fatal(err)
	}
	if string(raw) != old {
		t.Fatalf("old cache was overwritten: %q", raw)
	}
	assertNoTempFiles(t, dir)
}

func TestDownloadRejectsOversizedBody(t *testing.T) {
	// Declared size above the limit is rejected before reading the body.
	announced, _ := newTLSServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Length", "4096")
		w.WriteHeader(http.StatusOK)
		if _, err := w.Write(make([]byte, 4096)); err != nil {
			t.Logf("write: %v", err)
		}
	}))
	dir := t.TempDir()
	dest := filepath.Join(dir, "filter-8.txt")
	small := New(Options{Client: announced.Client(), AllowLoopback: true, MaxSize: 1024})
	if _, err := small.Download(context.Background(), announced.URL, dest); !errors.Is(err, ErrTooLarge) {
		t.Fatalf("announced size error = %v, want ErrTooLarge", err)
	}
	if _, err := os.Stat(dest); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("oversized download created %s", dest)
	}
	assertNoTempFiles(t, dir)

	// Chunked responses have no Content-Length; the streaming limit applies.
	chunked, chunkedFetcher := newTLSServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		flusher, _ := w.(http.Flusher)
		for i := 0; i < 8; i++ {
			fmt.Fprint(w, strings.Repeat("x", 256))
			if flusher != nil {
				flusher.Flush()
			}
		}
	}))
	small2 := New(Options{Client: chunkedFetcher.client, AllowLoopback: true, MaxSize: 1024})
	if _, err := small2.Download(context.Background(), chunked.URL, dest); !errors.Is(err, ErrTooLarge) {
		t.Fatalf("streamed size error = %v, want ErrTooLarge", err)
	}
	if _, err := os.Stat(dest); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("oversized chunked download created %s", dest)
	}
	assertNoTempFiles(t, dir)
}

func TestDownloadTimeout(t *testing.T) {
	block := make(chan struct{})
	ts, _ := newTLSServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		select {
		case <-block:
		case <-time.After(5 * time.Second):
		}
	}))
	// LIFO cleanup closes block before newTLSServer's ts.Close runs, and
	// prevents ServeHTTP from racing a spurious 200 OK on client timeout.
	t.Cleanup(func() { close(block) })
	client := ts.Client()
	client.Timeout = 100 * time.Millisecond
	f := New(Options{Client: client, AllowLoopback: true})

	dir := t.TempDir()
	dest := filepath.Join(dir, "filter-9.txt")
	start := time.Now()
	if _, err := f.Download(context.Background(), ts.URL+"/slow.txt", dest); err == nil {
		t.Fatal("timeout download succeeded")
	}
	if elapsed := time.Since(start); elapsed > 5*time.Second {
		t.Fatalf("timeout took %v", elapsed)
	}
	if _, err := os.Stat(dest); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("timed out download created %s", dest)
	}
	assertNoTempFiles(t, dir)
}

func TestDownloadRedirectPolicy(t *testing.T) {
	var mux http.ServeMux
	ts := httptest.NewTLSServer(&mux)
	t.Cleanup(ts.Close)
	mux.HandleFunc("/redirect", func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "/list.txt", http.StatusFound)
	})
	mux.HandleFunc("/list.txt", func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, "||ok.example^\n")
	})
	f := New(Options{Client: ts.Client(), AllowLoopback: true})

	dest := filepath.Join(t.TempDir(), "filter-1.txt")
	if _, err := f.Download(context.Background(), ts.URL+"/redirect", dest); err != nil {
		t.Fatalf("same-origin redirect failed: %v", err)
	}

	// A redirect to a non-https scheme must be refused before it is dialed.
	mux.HandleFunc("/redirect-scheme", func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "ftp://example.com/list.txt", http.StatusFound)
	})
	if _, err := f.Download(context.Background(), ts.URL+"/redirect-scheme", dest); !errors.Is(err, ErrInvalidURL) {
		t.Fatalf("scheme redirect error = %v, want ErrInvalidURL", err)
	}

	// Redirect loops are bounded.
	mux.HandleFunc("/loop", func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "/loop", http.StatusFound)
	})
	if _, err := f.Download(context.Background(), ts.URL+"/loop", dest); !errors.Is(err, ErrInvalidURL) {
		t.Fatalf("redirect loop error = %v, want ErrInvalidURL", err)
	}
}

func TestDownloadRejectedURLDoesNotReachServer(t *testing.T) {
	hits := 0
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits++
		fmt.Fprint(w, "||x.example^\n")
	}))
	defer ts.Close()

	f := Default() // no loopback allowance and plain http is not https
	dest := filepath.Join(t.TempDir(), "filter-1.txt")
	if _, err := f.Download(context.Background(), ts.URL, dest); !errors.Is(err, ErrInvalidURL) {
		t.Fatalf("error = %v, want ErrInvalidURL", err)
	}
	if hits != 0 {
		t.Fatalf("server was contacted %d times", hits)
	}
}

func TestDownloadConditionalNotModifiedAndMissingCache(t *testing.T) {
	etag := `"v1"`
	lastMod := "Wed, 21 Oct 2026 07:28:00 GMT"
	body := "||ads-v1.example^\n"
	var sawIfNoneMatch string
	var sawIfModSince string

	ts := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		sawIfNoneMatch = r.Header.Get("If-None-Match")
		sawIfModSince = r.Header.Get("If-Modified-Since")
		if sawIfNoneMatch == etag {
			w.Header().Set("ETag", etag)
			w.WriteHeader(http.StatusNotModified)
			return
		}
		w.Header().Set("ETag", etag)
		w.Header().Set("Last-Modified", lastMod)
		fmt.Fprint(w, body)
	}))
	defer ts.Close()

	f := New(Options{Client: ts.Client(), AllowLoopback: true})
	dest := filepath.Join(t.TempDir(), "filter-1.txt")

	// 1. Cold fetch downloads full body and captures validators.
	res1, err := f.DownloadConditional(context.Background(), ts.URL+"/list.txt", dest, Validators{})
	if err != nil {
		t.Fatalf("initial DownloadConditional: %v", err)
	}
	if res1.NotModified || res1.ETag != etag || res1.LastModified != lastMod {
		t.Fatalf("res1 = %+v", res1)
	}

	// 2. Matching validators hit 304 without rewriting dest.
	res2, err := f.DownloadConditional(context.Background(), ts.URL+"/list.txt", dest, Validators{
		ETag:         res1.ETag,
		LastModified: res1.LastModified,
	})
	if err != nil {
		t.Fatalf("304 DownloadConditional: %v", err)
	}
	if !res2.NotModified || sawIfNoneMatch != etag || sawIfModSince != lastMod {
		t.Fatalf("res2=%+v inm=%q ims=%q", res2, sawIfNoneMatch, sawIfModSince)
	}
	got, err := os.ReadFile(dest)
	if err != nil || string(got) != body {
		t.Fatalf("cached body after 304 = %q err=%v", string(got), err)
	}

	// 3. Missing local cache file must NOT send validators and must download fresh.
	if err := os.Remove(dest); err != nil {
		t.Fatal(err)
	}
	res3, err := f.DownloadConditional(context.Background(), ts.URL+"/list.txt", dest, Validators{
		ETag:         res1.ETag,
		LastModified: res1.LastModified,
	})
	if err != nil {
		t.Fatalf("missing cache DownloadConditional: %v", err)
	}
	if res3.NotModified || sawIfNoneMatch != "" || sawIfModSince != "" {
		t.Fatalf("missing cache sent validators: res3=%+v inm=%q ims=%q", res3, sawIfNoneMatch, sawIfModSince)
	}

	// 4. Updated ETag returns 200 and replaces file.
	etag = `"v2"`
	body = "||ads-v2.example^\n"
	res4, err := f.DownloadConditional(context.Background(), ts.URL+"/list.txt", dest, Validators{ETag: res3.ETag})
	if err != nil {
		t.Fatalf("updated DownloadConditional: %v", err)
	}
	if res4.NotModified || res4.ETag != `"v2"` {
		t.Fatalf("res4 = %+v", res4)
	}
	got, err = os.ReadFile(dest)
	if err != nil || string(got) != body {
		t.Fatalf("cached body after v2 = %q err=%v", string(got), err)
	}
}

func TestDownloadRetriesTransient5xxOnceAndSkips404(t *testing.T) {
	var hits503, hits404 int
	ts, f := newTLSServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/flaky":
			hits503++
			if hits503 == 1 {
				http.Error(w, "mirror busy", http.StatusServiceUnavailable)
				return
			}
			fmt.Fprint(w, "||recovered.example^\n")
		case "/missing":
			hits404++
			http.Error(w, "not found", http.StatusNotFound)
		}
	}))
	f.retryDelay = 10 * time.Millisecond

	dest := filepath.Join(t.TempDir(), "flaky.txt")
	n, err := f.Download(context.Background(), ts.URL+"/flaky", dest)
	if err != nil {
		t.Fatalf("transient 503 did not recover on retry: %v", err)
	}
	if hits503 != 2 || n == 0 {
		t.Fatalf("hits503=%d n=%d, want 2/>0", hits503, n)
	}

	dest404 := filepath.Join(t.TempDir(), "missing.txt")
	if _, err := f.Download(context.Background(), ts.URL+"/missing", dest404); err == nil {
		t.Fatal("expected 404 download to fail")
	}
	if hits404 != 1 {
		t.Fatalf("404 must not be retried: hits404=%d, want 1", hits404)
	}
}
