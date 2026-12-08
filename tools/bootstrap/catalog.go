package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/url"
	"regexp"
	"strings"
)

const maxCatalogBytes = 65536

var catalogIDPattern = regexp.MustCompile(`^[a-z0-9][a-z0-9-]{0,31}$`)
var catalogLabelPattern = regexp.MustCompile(`^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$`)
var catalogPathPattern = regexp.MustCompile(`^/[A-Za-z0-9._~%/@:+-]*$`)

type ruleCatalog struct {
	SchemaVersion int               `json:"schemaVersion"`
	Revision      int64             `json:"revision"`
	Items         []ruleCatalogItem `json:"items"`
}

type ruleCatalogItem struct {
	ID            string `json:"id"`
	Name          string `json:"name"`
	Category      string `json:"category"`
	Description   string `json:"description"`
	URL           string `json:"url"`
	ListType      string `json:"listType"`
	Format        string `json:"format"`
	Source        string `json:"source"`
	Special       string `json:"special,omitempty"`
	CompanionNote string `json:"companionNote,omitempty"`
	OverlapNote   string `json:"overlapNote,omitempty"`
}

func validCatalogHTTPSURL(raw string) bool {
	if len(raw) < 12 || len(raw) > 1200 || !strings.HasPrefix(raw, "https://") {
		return false
	}
	if strings.ContainsAny(raw, " \t\r\n|\"'`$") {
		return false
	}
	parsed, err := url.Parse(raw)
	if err != nil || parsed.Scheme != "https" || parsed.User != nil || parsed.RawQuery != "" || parsed.Fragment != "" {
		return false
	}
	host := strings.ToLower(parsed.Hostname())
	if host == "" || len(host) > 253 || parsed.Port() != "" {
		return false
	}
	labels := strings.Split(host, ".")
	if len(labels) < 2 {
		return false
	}
	tld := labels[len(labels)-1]
	if tld == "local" || tld == "localhost" || tld == "internal" || tld == "lan" || tld == "home" {
		return false
	}
	allDigits := true
	for _, r := range tld {
		if r < '0' || r > '9' {
			allDigits = false
			break
		}
	}
	if allDigits {
		return false
	}
	for _, label := range labels {
		if len(label) < 1 || len(label) > 63 || !catalogLabelPattern.MatchString(label) {
			return false
		}
	}
	return catalogPathPattern.MatchString(parsed.EscapedPath())
}

func validCatalogField(value string) bool {
	trimmed := strings.TrimSpace(value)
	return trimmed != "" && len(value) <= 256
}

func checkNoDuplicateJSONKeys(raw []byte) error {
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var walk func() error
	walk = func() error {
		tok, err := dec.Token()
		if err != nil {
			return err
		}
		delim, ok := tok.(json.Delim)
		if !ok {
			return nil
		}
		if delim == '{' {
			seen := make(map[string]struct{})
			for dec.More() {
				keyTok, err := dec.Token()
				if err != nil {
					return err
				}
				key, ok := keyTok.(string)
				if !ok {
					return errors.New("expected string key")
				}
				if _, dup := seen[key]; dup {
					return fmt.Errorf("duplicate json key: %q", key)
				}
				seen[key] = struct{}{}
				if err := walk(); err != nil {
					return err
				}
			}
			_, err := dec.Token() // consume '}'
			return err
		}
		if delim == '[' {
			for dec.More() {
				if err := walk(); err != nil {
					return err
				}
			}
			_, err := dec.Token() // consume ']'
			return err
		}
		return nil
	}
	if err := walk(); err != nil {
		return err
	}
	if _, err := dec.Token(); err != io.EOF {
		return errors.New("trailing json content")
	}
	return nil
}

func validateCatalogBytes(raw []byte) (int64, error) {
	if len(raw) == 0 || len(raw) > maxCatalogBytes {
		return 0, errors.New("catalog size out of bounds")
	}
	if err := checkNoDuplicateJSONKeys(raw); err != nil {
		return 0, fmt.Errorf("invalid catalog json: %w", err)
	}
	var cat ruleCatalog
	if err := json.Unmarshal(raw, &cat); err != nil {
		return 0, fmt.Errorf("invalid catalog json: %w", err)
	}
	if cat.SchemaVersion != 1 || cat.Revision <= 0 {
		return 0, errors.New("invalid catalog schemaVersion or revision")
	}
	if len(cat.Items) == 0 || len(cat.Items) > 64 {
		return 0, errors.New("invalid catalog item count")
	}
	seenIDs := make(map[string]struct{}, len(cat.Items))
	seenURLs := make(map[string]struct{}, len(cat.Items))
	for _, item := range cat.Items {
		if !catalogIDPattern.MatchString(item.ID) {
			return 0, fmt.Errorf("invalid catalog id: %q", item.ID)
		}
		if _, dup := seenIDs[item.ID]; dup {
			return 0, fmt.Errorf("duplicate catalog id: %q", item.ID)
		}
		seenIDs[item.ID] = struct{}{}
		if !validCatalogField(item.Name) || !validCatalogField(item.Category) || !validCatalogField(item.Description) || !validCatalogField(item.Source) {
			return 0, fmt.Errorf("invalid text field on %q", item.ID)
		}
		if item.Format != "adblock-dns" && item.Format != "domain-list" {
			return 0, fmt.Errorf("unsupported format on %q", item.ID)
		}
		if item.ListType != "block" {
			return 0, fmt.Errorf("unsupported listType on %q", item.ID)
		}
		if _, dup := seenURLs[item.URL]; dup {
			return 0, fmt.Errorf("duplicate url on %q", item.ID)
		}
		seenURLs[item.URL] = struct{}{}
		if item.Special == "shared" {
			if item.URL != "shared" {
				return 0, errors.New("shared entry must use url shared")
			}
		} else if item.Special != "" || !validCatalogHTTPSURL(item.URL) {
			return 0, fmt.Errorf("invalid catalog url on %q", item.ID)
		}
		if item.CompanionNote != "" && len(item.CompanionNote) > 256 {
			return 0, fmt.Errorf("invalid companionNote on %q", item.ID)
		}
		if item.OverlapNote != "" && len(item.OverlapNote) > 256 {
			return 0, fmt.Errorf("invalid overlapNote on %q", item.ID)
		}
	}
	return cat.Revision, nil
}

func runCatalogValidate(stdin io.Reader, stdout io.Writer) error {
	raw, err := io.ReadAll(io.LimitReader(stdin, maxCatalogBytes+1))
	if err != nil {
		return err
	}
	rev, err := validateCatalogBytes(raw)
	if err != nil {
		return err
	}
	_, err = fmt.Fprintf(stdout, "%d\n", rev)
	return err
}
