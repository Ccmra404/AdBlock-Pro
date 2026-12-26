package api

import (
	"encoding/json"
	"net/http"
	"testing"
)

func TestAppRulesCRUDAndCheckHostUID(t *testing.T) {
	env := newTestEnv(t, nil)

	// Seed global personal block rule.
	if st, raw := env.json(http.MethodPost, "/control/filtering/set_rules", map[string]any{
		"rules": []string{"||personal.example^"},
	}); st != http.StatusOK {
		t.Fatalf("seed set_rules = %d (%s)", st, raw)
	}

	// Baseline: global personal blocklist blocks personal.example for everyone.
	st, raw := env.json(http.MethodGet, "/control/filtering/check_host?name=personal.example&uid=10201", nil)
	if st != http.StatusOK {
		t.Fatalf("baseline check_host = %d (%s)", st, raw)
	}
	var before checkHostResponse
	if err := json.Unmarshal(raw, &before); err != nil {
		t.Fatal(err)
	}
	if before.Reason != "FilteredBlackList" {
		t.Fatalf("baseline reason = %q, want FilteredBlackList", before.Reason)
	}

	// Set per-app allow rule for UID 10201 only.
	st, raw = env.json(http.MethodPost, "/control/filtering/set_app_rules", map[string]any{
		"uid":   10201,
		"rules": []string{"@@||personal.example^", "||only10201.example^"},
	})
	if st != http.StatusOK {
		t.Fatalf("set_app_rules = %d (%s)", st, raw)
	}

	// Read back via GET /api/v1/filtering/app_rules.
	st, raw = env.json(http.MethodGet, "/api/v1/filtering/app_rules", nil)
	if st != http.StatusOK {
		t.Fatalf("get app_rules = %d (%s)", st, raw)
	}
	var listed struct {
		AppRules map[string][]string `json:"app_rules"`
	}
	if err := json.Unmarshal(raw, &listed); err != nil {
		t.Fatal(err)
	}
	if got := listed.AppRules["10201"]; len(got) != 2 {
		t.Fatalf("listed app_rules[10201] = %+v, want 2 entries", got)
	}

	// UID 10201 now gets NotFilteredWhiteList for personal.example and FilteredBlackList for only10201.example.
	st, raw = env.json(http.MethodGet, "/control/filtering/check_host?name=personal.example&uid=10201", nil)
	var allowRes checkHostResponse
	_ = json.Unmarshal(raw, &allowRes)
	if st != http.StatusOK || allowRes.Reason != "NotFilteredWhiteList" {
		t.Fatalf("uid 10201 personal.example = %d %+v, want NotFilteredWhiteList", st, allowRes)
	}
	st, raw = env.json(http.MethodGet, "/control/filtering/check_host?name=only10201.example&uid=10201", nil)
	var blockRes checkHostResponse
	_ = json.Unmarshal(raw, &blockRes)
	if st != http.StatusOK || blockRes.Reason != "FilteredBlackList" {
		t.Fatalf("uid 10201 only10201.example = %d %+v, want FilteredBlackList", st, blockRes)
	}

	// Other UIDs and global lookup remain completely unaffected.
	st, raw = env.json(http.MethodGet, "/control/filtering/check_host?name=personal.example&uid=10202", nil)
	var otherRes checkHostResponse
	_ = json.Unmarshal(raw, &otherRes)
	if st != http.StatusOK || otherRes.Reason != "FilteredBlackList" {
		t.Fatalf("uid 10202 personal.example = %d %+v, want FilteredBlackList", st, otherRes)
	}
	st, raw = env.json(http.MethodGet, "/control/filtering/check_host?name=only10201.example&uid=10202", nil)
	var otherNone checkHostResponse
	_ = json.Unmarshal(raw, &otherNone)
	if st != http.StatusOK || otherNone.Reason != "NotFilteredNotFound" {
		t.Fatalf("uid 10202 only10201.example = %d %+v, want NotFilteredNotFound", st, otherNone)
	}

	// Clearing rules removes the UID entry cleanly.
	st, raw = env.json(http.MethodPost, "/control/filtering/set_app_rules", map[string]any{
		"uid":   10201,
		"rules": []string{},
	})
	if st != http.StatusOK {
		t.Fatalf("clear app_rules = %d (%s)", st, raw)
	}
	st, raw = env.json(http.MethodGet, "/control/filtering/app_rules", nil)
	listed.AppRules = nil
	_ = json.Unmarshal(raw, &listed)
	if len(listed.AppRules) != 0 {
		t.Fatalf("expected empty app_rules after clear, got %+v", listed.AppRules)
	}

	// Validation: uid=0 and invalid check_host uid rejected with 400.
	if st, _ := env.json(http.MethodPost, "/control/filtering/set_app_rules", map[string]any{"uid": 0, "rules": []string{"a.example"}}); st != http.StatusBadRequest {
		t.Fatalf("uid=0 status = %d, want 400", st)
	}
	if st, _ := env.json(http.MethodGet, "/control/filtering/check_host?name=a.example&uid=bad", nil); st != http.StatusBadRequest {
		t.Fatalf("bad uid status = %d, want 400", st)
	}
}
