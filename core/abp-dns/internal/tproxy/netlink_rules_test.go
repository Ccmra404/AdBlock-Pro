//go:build linux

package tproxy

import (
	"bytes"
	"encoding/binary"
	"errors"
	"strings"
	"testing"
)

// ackForTest builds the NLMSG_ERROR acknowledgement the kernel sends for one
// request. code is the negated errno, or zero for success.
func ackForTest(code int32) []byte {
	msg := make([]byte, nlmsgHdrLen+4)
	binary.NativeEndian.PutUint32(msg[0:], uint32(len(msg)))
	binary.NativeEndian.PutUint16(msg[4:], nlmsgError)
	binary.NativeEndian.PutUint32(msg[nlmsgHdrLen:], uint32(code))
	return msg
}

// doneForTest builds the NLMSG_DONE terminator of a dump.
func doneForTest() []byte {
	msg := make([]byte, nlmsgHdrLen)
	binary.NativeEndian.PutUint32(msg[0:], nlmsgHdrLen)
	binary.NativeEndian.PutUint16(msg[4:], nlmsgDone)
	return msg
}

type fakeRuleConn struct {
	requests [][]byte
	acks     []int32
	dump     [][]byte
	err      error
	closed   bool
}

func (f *fakeRuleConn) exchange(msg []byte, dump bool) ([][]byte, error) {
	f.requests = append(f.requests, append([]byte(nil), msg...))
	if f.err != nil {
		return nil, f.err
	}
	if dump {
		return f.dump, nil
	}
	var code int32
	if len(f.acks) > 0 {
		code, f.acks = f.acks[0], f.acks[1:]
	}
	return [][]byte{ackForTest(code)}, nil
}

func (f *fakeRuleConn) close() error {
	f.closed = true
	return nil
}

func withFakeRules(t *testing.T, conn *fakeRuleConn) {
	t.Helper()
	previous := dialRules
	dialRules = func() (ruleConn, error) { return conn, nil }
	t.Cleanup(func() { dialRules = previous })
}

// decodeRequest splits one request into its netlink header and rule body.
func decodeRequest(t *testing.T, msg []byte) (typ, flags uint16, seq uint32, body []byte) {
	t.Helper()
	if len(msg) < nlmsgHdrLen+fibRuleHdrLen {
		t.Fatalf("message length = %d, want at least %d", len(msg), nlmsgHdrLen+fibRuleHdrLen)
	}
	if got := int(binary.NativeEndian.Uint32(msg[0:])); got != len(msg) {
		t.Fatalf("nlmsg_len = %d, want %d", got, len(msg))
	}
	return binary.NativeEndian.Uint16(msg[4:]),
		binary.NativeEndian.Uint16(msg[6:]),
		binary.NativeEndian.Uint32(msg[8:]),
		msg[nlmsgHdrLen:]
}

// decodeAttrs returns the rule attributes keyed by type, validating alignment.
func decodeAttrs(t *testing.T, body []byte) map[uint16][]byte {
	t.Helper()
	if len(body) < fibRuleHdrLen {
		t.Fatalf("rule body length = %d", len(body))
	}
	attrs := map[uint16][]byte{}
	rest := body[fibRuleHdrLen:]
	for len(rest) >= 4 {
		length := int(binary.NativeEndian.Uint16(rest[0:]))
		typ := binary.NativeEndian.Uint16(rest[2:])
		if length < 4 || length > len(rest) {
			t.Fatalf("attribute type %d has invalid length %d (left %d)", typ, length, len(rest))
		}
		if _, dup := attrs[typ]; dup {
			t.Fatalf("attribute type %d appears twice", typ)
		}
		attrs[typ] = rest[4:length]
		pad := (length + 3) &^ 3
		if pad > len(rest) {
			t.Fatalf("attribute type %d padding overruns the message", typ)
		}
		rest = rest[pad:]
	}
	if len(rest) != 0 {
		t.Fatalf("%d trailing bytes after the attribute list", len(rest))
	}
	return attrs
}

func TestRuleMessageLayout(t *testing.T) {
	spec := ruleSpec{
		Config: DefaultRuleConfig(),
		Proto:  ipProtoUDP,
		UID:    UIDRange{Start: DefaultMinUID, End: DefaultMaxUID},
		DPort:  dnsPort,
	}
	msg := spec.message(rtmNewRule, nlmsgRequest|nlmsgAck|nlmsgCreate|nlmsgExcl, 7)
	// Golden bytes: 16-byte nlmsghdr, 12-byte fib_rule_hdr and seven padded
	// rtattrs. Any change here would be rejected by the kernel.
	want := []byte{
		0x58, 0x00, 0x00, 0x00, // nlmsg_len = 88
		0x20, 0x00, // nlmsg_type = RTM_NEWRULE (32)
		0x05, 0x06, // nlmsg_flags = REQUEST|ACK|CREATE|EXCL (0x605)
		0x07, 0x00, 0x00, 0x00, // nlmsg_seq = 7
		0x00, 0x00, 0x00, 0x00, // nlmsg_pid = 0
		0x02, 0x00, 0x00, 0x00, // family = AF_INET, dst_len, src_len, tos
		0x00, 0x00, 0x00, 0x01, // table = 0 (FRA_TABLE wins), action = FR_ACT_TO_TBL
		0x00, 0x00, 0x00, 0x00, // fib_rule_hdr.flags = 0
		0x08, 0x00, 0x0f, 0x00, 0xec, 0x00, 0x00, 0x00, // FRA_TABLE = 236
		0x08, 0x00, 0x06, 0x00, 0x28, 0x23, 0x00, 0x00, // FRA_PRIORITY = 9000
		0x08, 0x00, 0x0a, 0x00, 0x00, 0x00, 0x00, 0x00, // FRA_FWMARK = 0
		0x08, 0x00, 0x10, 0x00, 0x00, 0x00, 0x00, 0x20, // FRA_FWMASK = 0x20000000
		0x0c, 0x00, 0x14, 0x00, 0x10, 0x27, 0x00, 0x00, // FRA_UID_RANGE start = 10000
		0xfe, 0xff, 0xff, 0xff, // FRA_UID_RANGE end = 4294967294
		0x05, 0x00, 0x16, 0x00, 0x11, 0x00, 0x00, 0x00, // FRA_IP_PROTO = 17 (3 pad)
		0x08, 0x00, 0x18, 0x00, 0x35, 0x00, 0x35, 0x00, // FRA_DPORT_RANGE = 53-53
	}
	if !bytes.Equal(msg, want) {
		t.Fatalf("message bytes differ\n got % x\nwant % x", msg, want)
	}
}

func TestRuleMessageAttributes(t *testing.T) {
	cfg := RuleConfig{Priority: 1234, Table: 2000, BypassMark: 0x40000000}
	spec := ruleSpec{Config: cfg, Proto: ipProtoTCP, UID: UIDRange{Start: 99900000, End: 99999999}, DPort: dnsPort}
	msg := spec.message(rtmDelRule, nlmsgRequest|nlmsgAck, 99)

	typ, flags, seq, body := decodeRequest(t, msg)
	if typ != rtmDelRule || flags != nlmsgRequest|nlmsgAck || seq != 99 {
		t.Fatalf("header = type %d flags %#x seq %d", typ, flags, seq)
	}
	if body[0] != afInet || body[7] != frActToTbl {
		t.Fatalf("fib_rule_hdr family/action = %d/%d", body[0], body[7])
	}
	attrs := decodeAttrs(t, body)
	if got := binary.NativeEndian.Uint32(attrs[fraTable]); got != 2000 {
		t.Fatalf("FRA_TABLE = %d, want 2000", got)
	}
	if got := binary.NativeEndian.Uint32(attrs[fraPriority]); got != 1234 {
		t.Fatalf("FRA_PRIORITY = %d, want 1234", got)
	}
	if got := binary.NativeEndian.Uint32(attrs[fraFwmark]); got != 0 {
		t.Fatalf("FRA_FWMARK = %d, want 0", got)
	}
	if got := binary.NativeEndian.Uint32(attrs[fraFwmask]); got != 0x40000000 {
		t.Fatalf("FRA_FWMASK = %#x, want 0x40000000", got)
	}
	uid := attrs[fraUIDRange]
	if len(uid) != 8 || binary.NativeEndian.Uint32(uid) != 99900000 || binary.NativeEndian.Uint32(uid[4:]) != 99999999 {
		t.Fatalf("FRA_UID_RANGE = % x", uid)
	}
	if got := attrs[fraIPProto]; len(got) != 1 || got[0] != ipProtoTCP {
		t.Fatalf("FRA_IP_PROTO = % x, want [6]", got)
	}
	port := attrs[fraDPortRange]
	if len(port) != 4 || binary.NativeEndian.Uint16(port) != 53 || binary.NativeEndian.Uint16(port[2:]) != 53 {
		t.Fatalf("FRA_DPORT_RANGE = % x", port)
	}
	// Attribute order is part of the wire format contract.
	order := []uint16{fraTable, fraPriority, fraFwmark, fraFwmask, fraUIDRange, fraIPProto, fraDPortRange}
	var seen []uint16
	rest := body[fibRuleHdrLen:]
	for len(rest) >= 4 {
		length := int(binary.NativeEndian.Uint16(rest[0:]))
		seen = append(seen, binary.NativeEndian.Uint16(rest[2:]))
		rest = rest[(length+3)&^3:]
	}
	if len(seen) != len(order) {
		t.Fatalf("attribute count = %d, want %d", len(seen), len(order))
	}
	for i := range order {
		if seen[i] != order[i] {
			t.Fatalf("attribute %d = %d, want %d (order %v)", i, seen[i], order[i], seen)
		}
	}
}

func TestDumpRuleRequest(t *testing.T) {
	msg := dumpRuleRequest(42)
	typ, flags, seq, body := decodeRequest(t, msg)
	if typ != rtmGetRule || flags != nlmsgRequest|nlmsgDump || seq != 42 {
		t.Fatalf("dump request = type %d flags %#x seq %d", typ, flags, seq)
	}
	if len(msg) != nlmsgHdrLen+fibRuleHdrLen || body[0] != afInet {
		t.Fatalf("dump request family/length = %d/%d", body[0], len(msg))
	}
}

func TestParseRuleMessage(t *testing.T) {
	spec := ruleSpec{
		Config: RuleConfig{Priority: DefaultRulePriority, Table: DefaultRouteTable, BypassMark: DefaultBypassMark},
		Proto:  ipProtoUDP,
		UID:    UIDRange{Start: 10000, End: 0xFFFFFFFE},
		DPort:  dnsPort,
	}
	got, ok := parseRuleMessage(spec.message(rtmNewRule, 0, 1))
	if !ok {
		t.Fatal("own rule was not recognised")
	}
	if got.Config.Priority != spec.Config.Priority || got.Config.Table != spec.Config.Table || got.Config.BypassMark != spec.Config.BypassMark {
		t.Fatalf("config = %+v, want %+v", got.Config, spec.Config)
	}
	if got.Proto != spec.Proto || got.UID != spec.UID || got.DPort != spec.DPort {
		t.Fatalf("rule = %+v, want %+v", got, spec)
	}

	// IPv6 rules are recognised with Family=afInet6; unknown families and
	// messages without a port range are ignored.
	ipv6 := spec.message(rtmNewRule, 0, 2)
	ipv6[nlmsgHdrLen] = afInet6
	if got6, ok := parseRuleMessage(ipv6); !ok || got6.Family != afInet6 {
		t.Fatalf("IPv6 rule = %+v, %v; want Family=%d", got6, ok, afInet6)
	}
	otherFamily := spec.message(rtmNewRule, 0, 2)
	otherFamily[nlmsgHdrLen] = 0
	if _, ok := parseRuleMessage(otherFamily); ok {
		t.Fatal("unsupported rule family was recognised")
	}
	// A legacy rule may carry its table in the header byte instead of FRA_TABLE.
	headerTable := spec.message(rtmNewRule, 0, 4)
	headerTable[nlmsgHdrLen+4] = 200
	headerTable = append(headerTable[:nlmsgHdrLen+fibRuleHdrLen], headerTable[nlmsgHdrLen+fibRuleHdrLen+8:]...)
	if got, ok := parseRuleMessage(headerTable); !ok || got.Config.Table != 200 {
		t.Fatalf("header table fallback = %+v, %v; want table 200", got.Config, ok)
	}
	noPort := spec.message(rtmNewRule, 0, 3)
	noPort = noPort[:len(noPort)-8]
	if _, ok := parseRuleMessage(noPort); ok {
		t.Fatal("rule without FRA_DPORT_RANGE was recognised")
	}
	if _, ok := parseRuleMessage(make([]byte, 4)); ok {
		t.Fatal("truncated message was recognised")
	}
}

func TestSplitNetlink(t *testing.T) {
	first := ackForTest(0)
	second := doneForTest()
	msgs, done, err := splitNetlink(append(append([]byte(nil), first...), second...))
	if err != nil || !done || len(msgs) != 2 {
		t.Fatalf("split = %d messages, done=%v, err=%v", len(msgs), done, err)
	}
	if _, _, err := splitNetlink([]byte{1, 2, 3}); err != nil {
		t.Fatalf("partial header must be ignored, got %v", err)
	}
	bad := make([]byte, nlmsgHdrLen)
	binary.NativeEndian.PutUint32(bad, 12)
	if _, _, err := splitNetlink(bad); err == nil {
		t.Fatal("message shorter than a netlink header parsed without error")
	}
}

func TestInstallRules(t *testing.T) {
	conn := &fakeRuleConn{}
	withFakeRules(t, conn)
	ranges := []UIDRange{{Start: 10000, End: 10000}, {Start: 20000, End: DefaultMaxUID}}
	if err := InstallRules(DefaultRuleConfig(), ranges); err != nil {
		t.Fatalf("InstallRules: %v", err)
	}
	if !conn.closed {
		t.Fatal("netlink socket was not closed")
	}
	if len(conn.requests) != 4 {
		t.Fatalf("requests = %d, want 4 (2 ranges x UDP/TCP)", len(conn.requests))
	}
	wantProtos := []uint8{ipProtoUDP, ipProtoTCP, ipProtoUDP, ipProtoTCP}
	wantRanges := []UIDRange{ranges[0], ranges[0], ranges[1], ranges[1]}
	for i, msg := range conn.requests {
		typ, flags, _, body := decodeRequest(t, msg)
		if typ != rtmNewRule || flags != nlmsgRequest|nlmsgAck|nlmsgCreate|nlmsgExcl {
			t.Fatalf("request %d = type %d flags %#x", i, typ, flags)
		}
		attrs := decodeAttrs(t, body)
		if binary.NativeEndian.Uint32(attrs[fraTable]) != DefaultRouteTable ||
			binary.NativeEndian.Uint32(attrs[fraPriority]) != DefaultRulePriority ||
			binary.NativeEndian.Uint32(attrs[fraFwmask]) != DefaultBypassMark {
			t.Fatalf("request %d has unexpected table/priority/mask", i)
		}
		uid := attrs[fraUIDRange]
		if binary.NativeEndian.Uint32(uid) != wantRanges[i].Start || binary.NativeEndian.Uint32(uid[4:]) != wantRanges[i].End {
			t.Fatalf("request %d uid range = %v, want %v", i, uid, wantRanges[i])
		}
		if attrs[fraIPProto][0] != wantProtos[i] {
			t.Fatalf("request %d proto = %d, want %d", i, attrs[fraIPProto][0], wantProtos[i])
		}
		if binary.NativeEndian.Uint16(attrs[fraDPortRange]) != dnsPort {
			t.Fatalf("request %d does not target port 53", i)
		}
	}
}

func TestInstallRulesToleratesExistingRules(t *testing.T) {
	conn := &fakeRuleConn{acks: []int32{0, -17, 0, 0}} // EEXIST on the TCP rule
	withFakeRules(t, conn)
	if err := InstallRules(DefaultRuleConfig(), []UIDRange{{Start: 10000, End: 10000}}); err != nil {
		t.Fatalf("EEXIST must be accepted, got %v", err)
	}
}

func TestInstallRulesReportsErrors(t *testing.T) {
	conn := &fakeRuleConn{acks: []int32{0, -13}} // EACCES
	withFakeRules(t, conn)
	err := InstallRules(DefaultRuleConfig(), []UIDRange{{Start: 10000, End: 10000}})
	if err == nil || !strings.Contains(err.Error(), "permission denied") {
		t.Fatalf("error = %v, want a decoded EACCES", err)
	}
	if !strings.Contains(err.Error(), "proto 6") {
		t.Fatalf("error = %v, want the failing protocol", err)
	}
}

func TestInstallRulesDialFailure(t *testing.T) {
	previous := dialRules
	dialRules = func() (ruleConn, error) { return nil, errors.New("no netlink") }
	t.Cleanup(func() { dialRules = previous })
	if err := InstallRules(DefaultRuleConfig(), []UIDRange{{Start: 10000, End: 10000}}); err == nil {
		t.Fatal("dial failure was not reported")
	}
}

func TestRemoveRules(t *testing.T) {
	conn := &fakeRuleConn{acks: []int32{0, 0, -2, -3}} // ENOENT and ESRCH are fine
	withFakeRules(t, conn)
	ranges := []UIDRange{{Start: 10000, End: 10000}, {Start: 20000, End: 30000}}
	if err := RemoveRules(DefaultRuleConfig(), ranges); err != nil {
		t.Fatalf("RemoveRules: %v", err)
	}
	if len(conn.requests) != 4 {
		t.Fatalf("requests = %d, want 4", len(conn.requests))
	}
	for i, msg := range conn.requests {
		typ, flags, _, body := decodeRequest(t, msg)
		if typ != rtmDelRule || flags != nlmsgRequest|nlmsgAck {
			t.Fatalf("request %d = type %d flags %#x", i, typ, flags)
		}
		attrs := decodeAttrs(t, body)
		if binary.NativeEndian.Uint32(attrs[fraPriority]) != DefaultRulePriority {
			t.Fatalf("request %d lost FRA_PRIORITY", i)
		}
	}
}

func TestRemoveRulesReportsUnexpectedErrors(t *testing.T) {
	conn := &fakeRuleConn{acks: []int32{-13}}
	withFakeRules(t, conn)
	if err := RemoveRules(DefaultRuleConfig(), []UIDRange{{Start: 10000, End: 10000}}); err == nil {
		t.Fatal("EACCES during cleanup was not reported")
	}
}

func TestProbeRuleAddsAndDeletesOneDummyRule(t *testing.T) {
	conn := &fakeRuleConn{}
	withFakeRules(t, conn)
	if err := ProbeRule(); err != nil {
		t.Fatalf("ProbeRule: %v", err)
	}
	if len(conn.requests) != 2 {
		t.Fatalf("requests = %d, want add then delete", len(conn.requests))
	}
	add, del := conn.requests[0], conn.requests[1]
	typ, flags, _, body := decodeRequest(t, add)
	if typ != rtmNewRule || flags != nlmsgRequest|nlmsgAck|nlmsgCreate|nlmsgExcl {
		t.Fatalf("probe add = type %d flags %#x", typ, flags)
	}
	attrs := decodeAttrs(t, body)
	if binary.NativeEndian.Uint32(attrs[fraPriority]) != probePriority {
		t.Fatalf("probe priority = %d, want %d", binary.NativeEndian.Uint32(attrs[fraPriority]), probePriority)
	}
	if binary.NativeEndian.Uint32(attrs[fraTable]) != DefaultRouteTable {
		t.Fatalf("probe table = %d, want %d", binary.NativeEndian.Uint32(attrs[fraTable]), DefaultRouteTable)
	}
	uid := attrs[fraUIDRange]
	if binary.NativeEndian.Uint32(uid) != DefaultMinUID || binary.NativeEndian.Uint32(uid[4:]) != DefaultMinUID {
		t.Fatalf("probe uid range = %v", uid)
	}
	if attrs[fraIPProto][0] != ipProtoUDP {
		t.Fatalf("probe proto = %d", attrs[fraIPProto][0])
	}
	if binary.NativeEndian.Uint16(attrs[fraDPortRange]) != dnsPort {
		t.Fatal("probe does not target port 53")
	}

	typ, flags, _, _ = decodeRequest(t, del)
	if typ != rtmDelRule || flags != nlmsgRequest|nlmsgAck {
		t.Fatalf("probe delete = type %d flags %#x", typ, flags)
	}
}

func TestProbeRuleReportsMissingPortRangeSupport(t *testing.T) {
	conn := &fakeRuleConn{acks: []int32{-22}} // EINVAL: FRA_DPORT_RANGE rejected
	withFakeRules(t, conn)
	err := ProbeRule()
	if err == nil || !strings.Contains(err.Error(), "invalid argument") {
		t.Fatalf("error = %v, want EINVAL", err)
	}
	if len(conn.requests) != 1 {
		t.Fatalf("requests = %d, want only the failed add", len(conn.requests))
	}
}

func TestCleanupPriorityDeletesMatchingRules(t *testing.T) {
	ours := ruleSpec{Config: DefaultRuleConfig(), Proto: ipProtoUDP, UID: UIDRange{Start: 10000, End: 20000}, DPort: dnsPort}
	other := ruleSpec{Config: RuleConfig{Priority: 8000, Table: 1000, BypassMark: DefaultBypassMark}, Proto: ipProtoTCP, UID: UIDRange{Start: 30000, End: 40000}, DPort: dnsPort}
	ipv6 := ours.message(rtmNewRule, 0, 4)
	ipv6[nlmsgHdrLen] = afInet6

	dump := append(append(append(append([]byte(nil),
		ours.message(rtmNewRule, 0, 1)...),
		other.message(rtmNewRule, 0, 2)...),
		ipv6...),
		doneForTest()...)
	conn := &fakeRuleConn{dump: [][]byte{dump}}
	withFakeRules(t, conn)

	if err := CleanupPriority(DefaultRulePriority); err != nil {
		t.Fatalf("CleanupPriority: %v", err)
	}
	if len(conn.requests) != 2 {
		t.Fatalf("requests = %d, want one dump and one delete", len(conn.requests))
	}
	if typ, flags, _, _ := decodeRequest(t, conn.requests[0]); typ != rtmGetRule || flags != nlmsgRequest|nlmsgDump {
		t.Fatalf("first request = type %d flags %#x, want a dump", typ, flags)
	}
	typ, flags, _, body := decodeRequest(t, conn.requests[1])
	if typ != rtmDelRule || flags != nlmsgRequest|nlmsgAck {
		t.Fatalf("delete = type %d flags %#x", typ, flags)
	}
	attrs := decodeAttrs(t, body)
	if binary.NativeEndian.Uint32(attrs[fraPriority]) != DefaultRulePriority {
		t.Fatal("cleanup delete lost the priority")
	}
	if uuid := attrs[fraUIDRange]; binary.NativeEndian.Uint32(uuid) != 10000 || binary.NativeEndian.Uint32(uuid[4:]) != 20000 {
		t.Fatalf("cleanup delete uid range = %v", uuid)
	}
	if attrs[fraIPProto][0] != ipProtoUDP {
		t.Fatalf("cleanup delete proto = %d", attrs[fraIPProto][0])
	}
}

func TestCleanupPriorityReportsDumpError(t *testing.T) {
	conn := &fakeRuleConn{dump: [][]byte{ackForTest(-13)}}
	withFakeRules(t, conn)
	err := CleanupPriority(DefaultRulePriority)
	if err == nil || !strings.Contains(err.Error(), "permission denied") {
		t.Fatalf("error = %v, want EACCES", err)
	}
}
