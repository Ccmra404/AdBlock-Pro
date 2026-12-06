package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"os/exec"
	"time"
)

func probeNetProxyStatus(controller string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()

	// BusyBox timeout leaves a watchdog alive with the DNS transition lock.
	cmd := exec.CommandContext(ctx, controller, "service", "status")
	cmd.WaitDelay = 250 * time.Millisecond
	output, err := cmd.Output()
	if err != nil {
		return "", errors.New("NetProxy controller did not return its service status")
	}
	return readNetProxyStatus(bytes.NewReader(output))
}

// NetProxy 8.7.4 reports the active backend only after verifying the live core.
func readNetProxyStatus(input io.Reader) (string, error) {
	const maxStatusBytes = 32 * 1024
	var status struct {
		Schema int    `json:"schema"`
		OK     bool   `json:"ok"`
		Code   string `json:"code"`
		Data   *struct {
			State        string `json:"state"`
			PID          *int   `json:"pid"`
			Backend      string `json:"active_backend"`
			OutboundMode string `json:"outbound_mode"`
		} `json:"data"`
	}
	raw, err := io.ReadAll(io.LimitReader(input, maxStatusBytes+1))
	if err != nil || len(raw) > maxStatusBytes || json.Unmarshal(raw, &status) != nil ||
		status.Schema != 1 || !status.OK || status.Code != "service.status" || status.Data == nil {
		return "", errors.New("NetProxy service status is unavailable or incompatible")
	}

	data := status.Data
	switch data.State {
	case "ready":
		if data.PID != nil && *data.PID > 1 {
			if data.Backend == "tun" {
				return "tun", nil
			}
			if data.Backend == "ebpf" {
				if data.OutboundMode == "Direct" {
					return "ebpf_direct", nil
				}
				return "ebpf", nil
			}
		}
	case "stopped", "failed":
		if data.PID == nil && data.Backend == "" {
			return "stopped", nil
		}
	}
	return "unknown", nil
}
