package main

import (
	"bytes"
	"encoding/json"
	"strings"
	"testing"
)

func TestQueryLogUpdatePreservesOtherSettings(t *testing.T) {
	input := `{"enabled":false,"interval":86400000,"anonymize_client_ip":false,"ignored":["private.example"],"ignored_enabled":true,"future":{"value":1}}`
	var out bytes.Buffer
	// An interrupted legacy observation may store its interval in hours;
	// the current v1 value is milliseconds and must be preserved.
	if err := writeQueryLogUpdate([]string{"24", "true", "true"}, strings.NewReader(input), &out); err != nil {
		t.Fatal(err)
	}
	var got map[string]json.RawMessage
	if err := json.Unmarshal(out.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	for key, want := range map[string]string{"enabled": "true", "interval": "86400000", "anonymize_client_ip": "true", "ignored": `["private.example"]`, "ignored_enabled": "true", "future": `{"value":1}`} {
		if string(got[key]) != want {
			t.Errorf("%s = %s, want %s", key, got[key], want)
		}
	}
}

func TestQueryLogUpdateRejectsInvalidInput(t *testing.T) {
	for _, tc := range []struct {
		args  []string
		input string
	}{
		{[]string{"24", "invalid", "true"}, `{}`},
		{[]string{"not-a-number", "true", "true"}, `{}`},
		{[]string{"24", "true", "true"}, `not-json`},
		{[]string{"24", "true", "true"}, `{"ignored":"not-array"}`},
	} {
		if err := writeQueryLogUpdate(tc.args, strings.NewReader(tc.input), &bytes.Buffer{}); err == nil {
			t.Fatalf("accepted invalid input: %v %s", tc.args, tc.input)
		}
	}
}
