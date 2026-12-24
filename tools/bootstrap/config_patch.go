package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"strconv"
)

const maxConfigPatchBytes = 8 * 1024 * 1024

func decodeJSONObject(input io.Reader) (map[string]json.RawMessage, error) {
	dec := json.NewDecoder(io.LimitReader(input, maxConfigPatchBytes))
	var obj map[string]json.RawMessage
	if err := dec.Decode(&obj); err != nil || obj == nil {
		return nil, errors.New("invalid JSON object")
	}
	if err := dec.Decode(new(any)); !errors.Is(err, io.EOF) {
		return nil, errors.New("unexpected trailing JSON")
	}
	return obj, nil
}

func encodePrettyJSON(output io.Writer, value any) error {
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	enc.SetIndent("", "  ")
	if err := enc.Encode(value); err != nil {
		return err
	}
	_, err := output.Write(buf.Bytes())
	return err
}

func readDNSPolicy(input io.Reader, output io.Writer) error {
	top, err := decodeJSONObject(input)
	if err != nil {
		return err
	}
	blockMode := "ip"
	optimistic := "on"
	canary := "off"
	aaaaPolicy := "off"

	if rawDNS, ok := top["dns"]; ok && len(rawDNS) > 0 && string(bytes.TrimSpace(rawDNS)) != "null" {
		var dnsObj map[string]json.RawMessage
		if err := json.Unmarshal(rawDNS, &dnsObj); err != nil || dnsObj == nil {
			return errors.New("invalid dns object")
		}
		var s string
		if raw, ok := dnsObj["block_mode"]; ok && json.Unmarshal(raw, &s) == nil {
			switch s {
			case "ip", "nxdomain", "refused":
				blockMode = s
			}
		}
		var b bool
		if raw, ok := dnsObj["optimistic_cache"]; ok && json.Unmarshal(raw, &b) == nil && !b {
			optimistic = "off"
		}
		if raw, ok := dnsObj["block_doh_canary"]; ok && json.Unmarshal(raw, &b) == nil && b {
			canary = "on"
		}
		if raw, ok := dnsObj["aaaa_policy"]; ok && json.Unmarshal(raw, &s) == nil {
			switch s {
			case "off", "ipv4_preferred", "nodata_all":
				aaaaPolicy = s
			}
		}
	}

	_, err = fmt.Fprintf(
		output,
		"block_mode=%s\noptimistic_cache=%s\nblock_doh_canary=%s\naaaa_policy=%s\n",
		blockMode, optimistic, canary, aaaaPolicy,
	)
	return err
}

func patchDNSPolicy(args []string, input io.Reader, output io.Writer) error {
	if len(args) != 4 {
		return errors.New("expected block_mode, optimistic_cache, block_doh_canary, and aaaa_policy")
	}
	mode, optimistic, canary, aaaaPolicy := args[0], args[1], args[2], args[3]
	switch mode {
	case "ip", "nxdomain", "refused":
	default:
		return errors.New("invalid block_mode")
	}
	if (optimistic != "true" && optimistic != "false") || (canary != "true" && canary != "false") {
		return errors.New("invalid boolean policy flag")
	}
	switch aaaaPolicy {
	case "off", "ipv4_preferred", "nodata_all":
	default:
		return errors.New("invalid aaaa_policy")
	}

	top, err := decodeJSONObject(input)
	if err != nil {
		return err
	}
	rawDNS, ok := top["dns"]
	if !ok {
		return errors.New("missing dns object")
	}
	var dnsObj map[string]json.RawMessage
	if err := json.Unmarshal(rawDNS, &dnsObj); err != nil || dnsObj == nil {
		return errors.New("invalid dns object")
	}
	dnsObj["block_mode"] = json.RawMessage(strconv.Quote(mode))
	dnsObj["optimistic_cache"] = json.RawMessage(optimistic)
	dnsObj["block_doh_canary"] = json.RawMessage(canary)
	dnsObj["aaaa_policy"] = json.RawMessage(strconv.Quote(aaaaPolicy))

	var updatedDNS bytes.Buffer
	enc := json.NewEncoder(&updatedDNS)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(dnsObj); err != nil {
		return err
	}
	top["dns"] = json.RawMessage(bytes.TrimSpace(updatedDNS.Bytes()))
	return encodePrettyJSON(output, top)
}

func patchQueryLogConfig(args []string, input io.Reader, output io.Writer) error {
	if len(args) != 2 {
		return errors.New("expected enabled and anonymize_client_ip")
	}
	enabled, anonymize := args[0], args[1]
	if (enabled != "true" && enabled != "false") || (anonymize != "true" && anonymize != "false") {
		return errors.New("invalid querylog boolean flag")
	}

	top, err := decodeJSONObject(input)
	if err != nil {
		return err
	}
	qlObj := map[string]json.RawMessage{}
	if rawQL, ok := top["querylog"]; ok && len(rawQL) > 0 && string(bytes.TrimSpace(rawQL)) != "null" {
		if err := json.Unmarshal(rawQL, &qlObj); err != nil || qlObj == nil {
			return errors.New("invalid querylog object")
		}
	}
	qlObj["enabled"] = json.RawMessage(enabled)
	qlObj["anonymize_client_ip"] = json.RawMessage(anonymize)

	var updatedQL bytes.Buffer
	enc := json.NewEncoder(&updatedQL)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(qlObj); err != nil {
		return err
	}
	top["querylog"] = json.RawMessage(bytes.TrimSpace(updatedQL.Bytes()))
	return encodePrettyJSON(output, top)
}
