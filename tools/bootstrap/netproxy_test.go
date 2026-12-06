package main

import (
	"strings"
	"testing"
)

func TestNetProxyServiceStatus(t *testing.T) {
	const prefix = `{"schema":1,"ok":true,"code":"service.status","data":`
	for _, tc := range []struct {
		data string
		want string
	}{
		{`{"state":"ready","pid":1234,"active_backend":"tun"}`, "tun"},
		{`{"state":"ready","pid":1234,"active_backend":"tun","outbound_mode":"Direct"}`, "tun"},
		{`{"state":"ready","pid":2345,"active_backend":"ebpf"}`, "ebpf"},
		{`{"state":"ready","pid":2345,"active_backend":"ebpf","outbound_mode":"Rule"}`, "ebpf"},
		{`{"state":"ready","pid":2345,"active_backend":"ebpf","outbound_mode":"Proxy"}`, "ebpf"},
		{`{"state":"ready","pid":2345,"active_backend":"ebpf","outbound_mode":"Direct"}`, "ebpf_direct"},
		{`{"state":"stopped","pid":null,"active_backend":null,"configured_backend":"tun"}`, "stopped"},
		{`{"state":"failed","pid":null,"active_backend":null}`, "stopped"},
		{`{"state":"starting","pid":1234,"active_backend":null}`, "unknown"},
		{`{"state":"ready","pid":1234,"active_backend":null,"configured_backend":"ebpf"}`, "unknown"},
		{`{"state":"stopped","pid":1234,"active_backend":null}`, "unknown"},
		{`{"state":"ready","pid":1,"active_backend":"tun"}`, "unknown"},
	} {
		got, err := readNetProxyStatus(strings.NewReader(prefix + tc.data + "}"))
		if err != nil || got != tc.want {
			t.Errorf("data %s: got %q, %v; want %q", tc.data, got, err, tc.want)
		}
	}
	for _, invalid := range []string{prefix + "null}", prefix + `{"state":"stopped"}}{}`,
		`{"schema":2,"ok":true,"code":"service.status","data":{"state":"stopped"}}`, strings.Repeat(" ", 32769)} {
		if _, err := readNetProxyStatus(strings.NewReader(invalid)); err == nil {
			t.Error("invalid status was accepted")
		}
	}
}
