package sni

import (
	"encoding/binary"
	"testing"
)

// buildNFQueuePacketMessage encodes one NFQNL_MSG_PACKET datagram with an
// optional NFQA_UID attribute.
func buildNFQueuePacketMessage(queue uint16, id uint32, payload []byte, uid *uint32) []byte {
	body := nfGenMsg(nfAFUnspec, queue)
	hdr := make([]byte, 4)
	binary.BigEndian.PutUint32(hdr, id)
	body = appendNFAttr(body, nfqaPacketHdr, hdr)
	body = appendNFAttr(body, nfqaPayload, payload)
	if uid != nil {
		value := make([]byte, 4)
		binary.BigEndian.PutUint32(value, *uid)
		body = appendNFAttr(body, nfqaUID, value)
	}
	msg := nfHeader(nfMessageType(nfqnlMsgPacket), 0, 1, len(body))
	copy(msg[nlmsgHdrLen:], body)
	return msg
}

// nfAttr is one decoded nfattr for assertions.
type nfAttr struct {
	Type uint16
	Data []byte
}

// splitNFAttrs decodes the attribute list of one netlink message.
func splitNFAttrs(t *testing.T, msg []byte) []nfAttr {
	t.Helper()
	if len(msg) < nlmsgHdrLen+nfGenMsgLen {
		t.Fatalf("message too short: %d", len(msg))
	}
	attrs := msg[nlmsgHdrLen+nfGenMsgLen:]
	var out []nfAttr
	for len(attrs) >= 4 {
		length := int(binary.NativeEndian.Uint16(attrs[0:2]))
		typ := binary.NativeEndian.Uint16(attrs[2:4])
		if length < 4 || length > len(attrs) {
			t.Fatalf("bad attribute length %d (have %d)", length, len(attrs))
		}
		out = append(out, nfAttr{Type: typ, Data: attrs[4:length]})
		pad := (length + 3) &^ 3
		if pad > len(attrs) {
			break
		}
		attrs = attrs[pad:]
	}
	return out
}

func findNFAttr(attrs []nfAttr, typ uint16) ([]byte, bool) {
	for _, attr := range attrs {
		if attr.Type == typ {
			return attr.Data, true
		}
	}
	return nil, false
}

func TestNFQueueConfigCommandMessage(t *testing.T) {
	msg := nfQueueConfigCommand(5353, nfAFInet6, nfqnlCfgCmdPfBind)
	if got := binary.NativeEndian.Uint32(msg[0:4]); got != uint32(len(msg)) {
		t.Fatalf("nlmsg_len = %d, want %d", got, len(msg))
	}
	if got := binary.NativeEndian.Uint16(msg[4:6]); got != 0x0302 {
		t.Fatalf("nlmsg_type = %#x, want 0x0302", got)
	}
	if got := binary.NativeEndian.Uint16(msg[6:8]); got != nlmFRequest|nlmFAck {
		t.Fatalf("nlmsg_flags = %#x", got)
	}
	if got := binary.BigEndian.Uint16(msg[nlmsgHdrLen+2 : nlmsgHdrLen+4]); got != 5353 {
		t.Fatalf("res_id = %d, want 5353", got)
	}
	data, ok := findNFAttr(splitNFAttrs(t, msg), nfqaCfgCmd)
	if !ok {
		t.Fatal("missing NFQA_CFG_CMD")
	}
	if len(data) < 4 {
		t.Fatalf("config command too short: %d", len(data))
	}
	if data[0] != nfqnlCfgCmdPfBind {
		t.Fatalf("command = %d, want PF_BIND", data[0])
	}
	if got := binary.BigEndian.Uint16(data[2:4]); got != nfAFInet6 {
		t.Fatalf("pf = %d, want %d", got, nfAFInet6)
	}
}

func TestNFQueueConfigParamsMessage(t *testing.T) {
	msg := nfQueueConfigParams(5353, nfCopyRange, nfqnlCopyPacket)
	data, ok := findNFAttr(splitNFAttrs(t, msg), nfqaCfgParams)
	if !ok {
		t.Fatal("missing NFQA_CFG_PARAMS")
	}
	if len(data) < 5 {
		t.Fatalf("params too short: %d", len(data))
	}
	if got := binary.BigEndian.Uint32(data[0:4]); got != nfCopyRange {
		t.Fatalf("copy_range = %d, want %d", got, nfCopyRange)
	}
	if data[4] != nfqnlCopyPacket {
		t.Fatalf("copy_mode = %d, want packet", data[4])
	}
}

func TestNFQueueConfigFlagsMessage(t *testing.T) {
	flags := uint32(nfqaCfgFUIDGID | nfqaCfgFFailOpen)
	msg := nfQueueConfigFlags(5353, flags, flags)
	attrs := splitNFAttrs(t, msg)
	mask, ok := findNFAttr(attrs, nfqaCfgMask)
	if !ok || len(mask) < 4 {
		t.Fatal("missing NFQA_CFG_MASK")
	}
	if got := binary.BigEndian.Uint32(mask[0:4]); got&nfqaCfgFUIDGID == 0 {
		t.Fatalf("mask = %#x missing UID/GID", got)
	}
	value, ok := findNFAttr(attrs, nfqaCfgFlags)
	if !ok || len(value) < 4 {
		t.Fatal("missing NFQA_CFG_FLAGS")
	}
	if got := binary.BigEndian.Uint32(value[0:4]); got&nfqaCfgFUIDGID == 0 {
		t.Fatalf("flags = %#x missing UID/GID", got)
	}
}

func TestNFQueueVerdictIsAccept(t *testing.T) {
	if nfAccept != 1 {
		t.Fatalf("NF_ACCEPT = %d, want 1", nfAccept)
	}
	msg := nfVerdictMessage(5353, 4242, nfAccept)
	if got := binary.NativeEndian.Uint16(msg[4:6]); got != 0x0301 {
		t.Fatalf("nlmsg_type = %#x, want 0x0301", got)
	}
	if got := binary.BigEndian.Uint16(msg[nlmsgHdrLen+2 : nlmsgHdrLen+4]); got != 5353 {
		t.Fatalf("res_id = %d, want 5353", got)
	}
	data, ok := findNFAttr(splitNFAttrs(t, msg), nfqaVerdictHdr)
	if !ok || len(data) < 8 {
		t.Fatal("missing NFQA_VERDICT_HDR")
	}
	if got := binary.BigEndian.Uint32(data[0:4]); got != nfAccept {
		t.Fatalf("verdict = %d, want NF_ACCEPT", got)
	}
	if got := binary.BigEndian.Uint32(data[4:8]); got != 4242 {
		t.Fatalf("packet id = %d, want 4242", got)
	}
}

func TestNFQueueVerdictMarkMessage(t *testing.T) {
	msg := nfVerdictMarkMessage(DefaultBlockQueueNum, 77, nfAccept, DefaultBlockMark)
	if got := binary.BigEndian.Uint16(msg[nlmsgHdrLen+2 : nlmsgHdrLen+4]); got != DefaultBlockQueueNum {
		t.Fatalf("res_id = %d, want %d", got, DefaultBlockQueueNum)
	}
	attrs := splitNFAttrs(t, msg)
	verdict, ok := findNFAttr(attrs, nfqaVerdictHdr)
	if !ok || len(verdict) < 8 {
		t.Fatal("missing NFQA_VERDICT_HDR")
	}
	if got := binary.BigEndian.Uint32(verdict[0:4]); got != nfAccept {
		t.Fatalf("verdict = %d, want NF_ACCEPT", got)
	}
	if got := binary.BigEndian.Uint32(verdict[4:8]); got != 77 {
		t.Fatalf("packet id = %d, want 77", got)
	}
	mark, ok := findNFAttr(attrs, nfqaMark)
	if !ok || len(mark) < 4 {
		t.Fatal("missing NFQA_MARK")
	}
	if got := binary.BigEndian.Uint32(mark[0:4]); got != DefaultBlockMark {
		t.Fatalf("mark = %#x, want %#x", got, DefaultBlockMark)
	}

	// Plain accept verdicts must never attach NFQA_MARK (it overwrites skb->mark).
	plain := nfVerdictMessage(DefaultBlockQueueNum, 78, nfAccept)
	if _, hasMark := findNFAttr(splitNFAttrs(t, plain), nfqaMark); hasMark {
		t.Fatal("plain nfVerdictMessage must not carry NFQA_MARK")
	}
}

func TestParseNFQueuePacket(t *testing.T) {
	payload := buildIPv4Packet(wrapTCP(buildClientHello("example.com", true, 0x0301)))
	uid := uint32(10123)
	msg := buildNFQueuePacketMessage(5353, 4242, payload, &uid)

	pkt, ok := parseNFQueuePacket(msg)
	if !ok {
		t.Fatal("parseNFQueuePacket failed")
	}
	if pkt.ID != 4242 {
		t.Fatalf("packet id = %d, want 4242", pkt.ID)
	}
	if !pkt.HasUID || pkt.UID != uid {
		t.Fatalf("uid = %d (has %v), want %d", pkt.UID, pkt.HasUID, uid)
	}
	if got, found := ExtractSNIFromIPPacket(pkt.Payload); !found || got != "example.com" {
		t.Fatalf("payload SNI = %q, %v", got, found)
	}

	// Verify NFQA_MARK round-trip so Android netd routing marks are preserved.
	body := nfGenMsg(nfAFUnspec, DefaultBlockQueueNum)
	hdr := make([]byte, 4)
	binary.BigEndian.PutUint32(hdr, 99)
	body = appendNFAttr(body, nfqaPacketHdr, hdr)
	body = appendNFAttr(body, nfqaMark, binary.BigEndian.AppendUint32(nil, 0x000d0066))
	body = appendNFAttr(body, nfqaPayload, payload)
	markedMsg := nfHeader(nfMessageType(nfqnlMsgPacket), 0, 1, len(body))
	copy(markedMsg[nlmsgHdrLen:], body)
	markedPkt, ok := parseNFQueuePacket(markedMsg)
	if !ok || markedPkt.Mark != 0x000d0066 {
		t.Fatalf("parsed mark = %#x (ok=%v), want 0x000d0066", markedPkt.Mark, ok)
	}
}

func TestParseNFQueuePacketWithoutUID(t *testing.T) {
	msg := buildNFQueuePacketMessage(5353, 7, []byte("not tls"), nil)
	pkt, ok := parseNFQueuePacket(msg)
	if !ok {
		t.Fatal("parseNFQueuePacket failed")
	}
	if pkt.HasUID {
		t.Fatal("unexpected UID attribute")
	}
	if string(pkt.Payload) != "not tls" {
		t.Fatalf("payload = %q", pkt.Payload)
	}
}

func TestParseNFQueuePacketMalformed(t *testing.T) {
	valid := buildNFQueuePacketMessage(5353, 9, []byte{0x45, 0x00, 0x00, 0x14}, nil)
	badAttr := append([]byte(nil), valid...)
	// Zero the first attribute length so the scan has to stop.
	binary.NativeEndian.PutUint16(badAttr[nlmsgHdrLen+nfGenMsgLen:], 0)
	oversized := append([]byte(nil), valid...)
	binary.NativeEndian.PutUint16(oversized[nlmsgHdrLen+nfGenMsgLen:], 0xffff)

	cases := map[string][]byte{
		"empty":          nil,
		"short header":   valid[:nlmsgHdrLen],
		"short datagram": valid[:len(valid)-1],
		"random":         []byte{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20},
		"wrong type":     nfQueueConfigParams(5353, nfCopyRange, nfqnlCopyPacket),
		"zero attr len":  badAttr,
		"oversized attr": oversized,
	}
	for name, msg := range cases {
		func() {
			defer func() {
				if r := recover(); r != nil {
					t.Fatalf("%s: panic: %v", name, r)
				}
			}()
			_, _ = parseNFQueuePacket(msg)
		}()
	}
}
