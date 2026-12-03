package main

import (
	"encoding/json"
	"errors"
	"io"
	"strconv"
)

// Keep every upstream setting, including ignored domains and future fields.
func writeQueryLogUpdate(args []string, input io.Reader, output io.Writer) error {
	if len(args) != 3 {
		return errors.New("expected interval, enabled and anonymize")
	}
	_, err := strconv.ParseUint(args[0], 10, 63)
	if err != nil {
		return errors.New("invalid query-log interval")
	}
	if (args[1] != "true" && args[1] != "false") || (args[2] != "true" && args[2] != "false") {
		return errors.New("invalid query-log flags")
	}
	var config map[string]json.RawMessage
	if err := json.NewDecoder(io.LimitReader(input, 1024*1024)).Decode(&config); err != nil || config == nil {
		return errors.New("invalid query-log configuration")
	}
	var ignored []string
	if json.Unmarshal(config["ignored"], &ignored) != nil || ignored == nil {
		return errors.New("invalid query-log ignored domains")
	}
	var interval json.Number
	if json.Unmarshal(config["interval"], &interval) != nil {
		return errors.New("invalid query-log interval")
	}
	if _, err := strconv.ParseUint(interval.String(), 10, 63); err != nil {
		return errors.New("invalid query-log interval")
	}
	config["enabled"] = json.RawMessage(args[1])
	config["anonymize_client_ip"] = json.RawMessage(args[2])
	return json.NewEncoder(output).Encode(config)
}
