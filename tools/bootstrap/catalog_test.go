package main

import (
	"bytes"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestValidateBundledCatalog(t *testing.T) {
	raw, err := os.ReadFile(filepath.Join("..", "..", "rules", "catalog.json"))
	if err != nil {
		t.Fatalf("read bundled catalog: %v", err)
	}
	var out bytes.Buffer
	if err := runCatalogValidate(bytes.NewReader(raw), &out); err != nil {
		t.Fatalf("bundled catalog failed validation: %v", err)
	}
	if strings.TrimSpace(out.String()) == "" {
		t.Fatalf("expected revision output")
	}
}

func TestValidateCatalogRejectsInvalidPayloads(t *testing.T) {
	cases := []struct {
		name string
		body string
	}{
		{"invalid json", `{"schemaVersion":1,"revision":1,"items":[`},
		{"bad schema", `{"schemaVersion":2,"revision":1,"items":[{"id":"a","name":"A","category":"c","description":"d","url":"https://example.com/a.txt","listType":"block","format":"adblock-dns","source":"s"}]}`},
		{"http url", `{"schemaVersion":1,"revision":1,"items":[{"id":"a","name":"A","category":"c","description":"d","url":"http://example.com/a.txt","listType":"block","format":"adblock-dns","source":"s"}]}`},
		{"local host", `{"schemaVersion":1,"revision":1,"items":[{"id":"a","name":"A","category":"c","description":"d","url":"https://router.local/a.txt","listType":"block","format":"adblock-dns","source":"s"}]}`},
		{"duplicate id", `{"schemaVersion":1,"revision":1,"items":[{"id":"a","name":"A","category":"c","description":"d","url":"https://example.com/a.txt","listType":"block","format":"adblock-dns","source":"s"},{"id":"a","name":"B","category":"c","description":"d","url":"https://example.com/b.txt","listType":"block","format":"adblock-dns","source":"s"}]}`},
		{"bad format", `{"schemaVersion":1,"revision":1,"items":[{"id":"a","name":"A","category":"c","description":"d","url":"https://example.com/a.txt","listType":"block","format":"script","source":"s"}]}`},
		{"duplicate top key", `{"schemaVersion":1,"schemaVersion":1,"revision":1,"items":[{"id":"a","name":"A","category":"c","description":"d","url":"https://example.com/a.txt","listType":"block","format":"adblock-dns","source":"s"}]}`},
		{"duplicate item key", `{"schemaVersion":1,"revision":1,"items":[{"id":"a","id":"b","name":"A","category":"c","description":"d","url":"https://example.com/a.txt","listType":"block","format":"adblock-dns","source":"s"}]}`},
	}
	for _, tc := range cases {
		if _, err := validateCatalogBytes([]byte(tc.body)); err == nil {
			t.Fatalf("%s: expected validation error", tc.name)
		}
	}
}
