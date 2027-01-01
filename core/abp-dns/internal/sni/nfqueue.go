// Netlink NFQUEUE wire-format helpers shared by the Linux implementation and
// its tests. They build and parse raw nlmsghdr / nfgenmsg / nfattr structures
// with the Go standard library only.
package sni

import (
	"encoding/binary"
	"errors"
	"sync/atomic"
)

// DefaultQueueNum is the packet queue used when the caller does not choose one.
const DefaultQueueNum uint16 = 5353

// DefaultBlockQueueNum is the dedicated NFQUEUE used for optional fail-open
// zero-MitM SNI enforcement (separate from observe-only queue 5353).
const DefaultBlockQueueNum uint16 = 5595

// DefaultBlockMark is the fwmark applied via NFQA_MARK to blocked SNI packets
// so the immediately following filter/OUTPUT rule rejects them with TCP RST
// (or ICMP port-unreachable for UDP QUIC). Disjoint from TPROXY (0x10000000),
// bypass (0x20000000), and Android netd's low 20 bits.
const DefaultBlockMark uint32 = 0x40000000

// nfCopyRange is large enough for IP/TCP/UDP headers plus a full TLS
// ClientHello or QUIC Initial packet while keeping netlink datagrams small.
const nfCopyRange = 2048

// ErrUnsupported is returned by the non-Linux stub.
var ErrUnsupported = errors.New("sni: NFQUEUE observation is only supported on Linux")

const (
	// linux/netlink.h
	nlmsgHdrLen = 16
	nfGenMsgLen = 4
	nlmFRequest = 0x1
	nlmFAck     = 0x4

	// linux/netfilter/nfnetlink.h
	nfnetlinkSubsysQueue = 3
	nfnetlinkV0          = 0

	// linux/netfilter/nfnetlink_queue.h - message types.
	nfqnlMsgPacket  = 0
	nfqnlMsgVerdict = 1
	nfqnlMsgConfig  = 2

	// Configuration commands (struct nfqnl_msg_config_cmd.command).
	nfqnlCfgCmdNone     = 0
	nfqnlCfgCmdBind     = 1
	nfqnlCfgCmdUnbind   = 2
	nfqnlCfgCmdPfBind   = 3
	nfqnlCfgCmdPfUnbind = 4

	// Copy modes.
	nfqnlCopyNone   = 0
	nfqnlCopyMeta   = 1
	nfqnlCopyPacket = 2

	// Configuration attributes.
	nfqaCfgCmd        = 1
	nfqaCfgParams     = 2
	nfqaCfgQueueMaxLn = 3
	nfqaCfgMask       = 4
	nfqaCfgFlags      = 5
	nfqaCfgPfBind     = 6

	// Packet attributes.
	nfqaPacketHdr  = 1
	nfqaVerdictHdr = 2
	nfqaMark       = 3
	nfqaPayload    = 10
	nfqaUID        = 16

	// Queue flags.
	nfqaCfgFUIDGID   = 1 << 0
	nfqaCfgFFailOpen = 1 << 2

	// Netfilter verdicts.
	nfDrop   = 0
	nfAccept = 1

	// Address families used by the netfilter messages.
	nfAFUnspec = 0
	nfAFInet   = 2
	nfAFInet6  = 10
)

// nfSequence numbers every netlink request so acknowledgements can be matched.
var nfSequence atomic.Uint32

func nextNFSequence() uint32 {
	return nfSequence.Add(1)
}

// nfMessageType combines the nfnetlink subsystem and message type.
func nfMessageType(msg uint8) uint16 {
	return uint16(nfnetlinkSubsysQueue)<<8 | uint16(msg)
}

// nfHeader builds an nlmsghdr with room for bodyLen bytes after it.
func nfHeader(msgType, flags uint16, seq uint32, bodyLen int) []byte {
	msg := make([]byte, nlmsgHdrLen+bodyLen)
	binary.NativeEndian.PutUint32(msg[0:], uint32(len(msg)))
	binary.NativeEndian.PutUint16(msg[4:], msgType)
	binary.NativeEndian.PutUint16(msg[6:], flags)
	binary.NativeEndian.PutUint32(msg[8:], seq)
	// nlmsg_pid stays zero: the kernel fills it from the sending socket.
	return msg
}

// nfGenMsg builds the 4-byte nfgenmsg body (family, version, res_id).
func nfGenMsg(family uint8, queue uint16) []byte {
	b := make([]byte, 4)
	b[0] = family
	b[1] = nfnetlinkV0
	binary.BigEndian.PutUint16(b[2:], queue)
	return b
}

// appendNFAttr appends one nfattr with 4-byte alignment padding.
func appendNFAttr(buf []byte, typ uint16, data []byte) []byte {
	buf = binary.NativeEndian.AppendUint16(buf, uint16(4+len(data)))
	buf = binary.NativeEndian.AppendUint16(buf, typ)
	buf = append(buf, data...)
	for len(buf)%4 != 0 {
		buf = append(buf, 0)
	}
	return buf
}

// nfQueueConfigCommand encodes NFQNL_CFG_CMD_PF_BIND / NFQNL_CFG_CMD_BIND.
// pf is carried in the command payload; the nfgenmsg family is AF_UNSPEC, as
// libnetfilter_queue does.
func nfQueueConfigCommand(queue uint16, pf uint8, cmd uint8) []byte {
	body := nfGenMsg(nfAFUnspec, queue)
	command := []byte{cmd, 0}
	command = binary.BigEndian.AppendUint16(command, uint16(pf))
	body = appendNFAttr(body, nfqaCfgCmd, command)
	msg := nfHeader(nfMessageType(nfqnlMsgConfig), nlmFRequest|nlmFAck, nextNFSequence(), len(body))
	copy(msg[nlmsgHdrLen:], body)
	return msg
}

// nfQueueConfigParams sets the copy mode and copy range.
func nfQueueConfigParams(queue uint16, copyRange uint32, mode uint8) []byte {
	body := nfGenMsg(nfAFUnspec, queue)
	params := binary.BigEndian.AppendUint32(nil, copyRange)
	params = append(params, mode)
	body = appendNFAttr(body, nfqaCfgParams, params)
	msg := nfHeader(nfMessageType(nfqnlMsgConfig), nlmFRequest|nlmFAck, nextNFSequence(), len(body))
	copy(msg[nlmsgHdrLen:], body)
	return msg
}

// nfQueueConfigFlags enables queue flags. mask limits which flags change.
func nfQueueConfigFlags(queue uint16, mask, flags uint32) []byte {
	body := nfGenMsg(nfAFUnspec, queue)
	body = appendNFAttr(body, nfqaCfgMask, binary.BigEndian.AppendUint32(nil, mask))
	body = appendNFAttr(body, nfqaCfgFlags, binary.BigEndian.AppendUint32(nil, flags))
	msg := nfHeader(nfMessageType(nfqnlMsgConfig), nlmFRequest|nlmFAck, nextNFSequence(), len(body))
	copy(msg[nlmsgHdrLen:], body)
	return msg
}

const (
	nfVerdictPlainLen = nlmsgHdrLen + nfGenMsgLen + 12 // nfqaVerdictHdr (4+8)
	nfVerdictMarkLen  = nfVerdictPlainLen + 8          // + nfqaMark (4+4)
)

func encodeNFVerdict(dst []byte, queue uint16, packetID uint32, verdict uint32, mark uint32, withMark bool) int {
	total := nfVerdictPlainLen
	if withMark {
		total = nfVerdictMarkLen
	}
	clear(dst[:total])
	binary.NativeEndian.PutUint32(dst[0:4], uint32(total))
	binary.NativeEndian.PutUint16(dst[4:6], nfMessageType(nfqnlMsgVerdict))
	binary.NativeEndian.PutUint16(dst[6:8], nlmFRequest)
	binary.NativeEndian.PutUint32(dst[8:12], nextNFSequence())
	dst[nlmsgHdrLen] = nfAFUnspec
	dst[nlmsgHdrLen+1] = nfnetlinkV0
	binary.BigEndian.PutUint16(dst[nlmsgHdrLen+2:nlmsgHdrLen+4], queue)

	off := nlmsgHdrLen + nfGenMsgLen
	binary.NativeEndian.PutUint16(dst[off:off+2], 12)
	binary.NativeEndian.PutUint16(dst[off+2:off+4], nfqaVerdictHdr)
	binary.BigEndian.PutUint32(dst[off+4:off+8], verdict)
	binary.BigEndian.PutUint32(dst[off+8:off+12], packetID)
	if withMark {
		off += 12
		binary.NativeEndian.PutUint16(dst[off:off+2], 8)
		binary.NativeEndian.PutUint16(dst[off+2:off+4], nfqaMark)
		binary.BigEndian.PutUint32(dst[off+4:off+8], mark)
	}
	return total
}

// nfVerdictMessage accepts or drops one queued packet.
func nfVerdictMessage(queue uint16, packetID uint32, verdict uint32) []byte {
	msg := make([]byte, nfVerdictPlainLen)
	encodeNFVerdict(msg, queue, packetID, verdict, 0, false)
	return msg
}

// nfVerdictMarkMessage sets both verdict and NFQA_MARK (network byte order) so
// blocked packets accepted out of mangle/OUTPUT are immediately rejected with
// TCP RST / ICMP unreachable in filter/OUTPUT without modifying allowed skb marks.
func nfVerdictMarkMessage(queue uint16, packetID uint32, verdict uint32, mark uint32) []byte {
	msg := make([]byte, nfVerdictMarkLen)
	encodeNFVerdict(msg, queue, packetID, verdict, mark, true)
	return msg
}

// nfPacket is one decoded NFQNL_MSG_PACKET message.
type nfPacket struct {
	ID      uint32
	Payload []byte
	UID     uint32
	HasUID  bool
	Mark    uint32
}

// parseNFQueuePacket decodes one NFQNL_MSG_PACKET datagram. It returns false
// when the packet id header is missing, because without it the packet cannot
// be verdict-ed. Malformed trailing attributes stop the scan but keep whatever
// was decoded before them so the packet can still be accepted.
func parseNFQueuePacket(msg []byte) (nfPacket, bool) {
	if len(msg) < nlmsgHdrLen+nfGenMsgLen {
		return nfPacket{}, false
	}
	length := int(binary.NativeEndian.Uint32(msg[0:4]))
	if length < nlmsgHdrLen+nfGenMsgLen || length > len(msg) {
		return nfPacket{}, false
	}
	msg = msg[:length]
	if binary.NativeEndian.Uint16(msg[4:]) != nfMessageType(nfqnlMsgPacket) {
		return nfPacket{}, false
	}

	var (
		pkt     nfPacket
		haveHdr bool
		attrs   = msg[nlmsgHdrLen+nfGenMsgLen:]
	)
	for len(attrs) >= 4 {
		attrLen := int(binary.NativeEndian.Uint16(attrs[0:2]))
		attrType := binary.NativeEndian.Uint16(attrs[2:4])
		if attrLen < 4 || attrLen > len(attrs) {
			break
		}
		data := attrs[4:attrLen]
		switch attrType {
		case nfqaPacketHdr:
			if len(data) >= 4 {
				pkt.ID = binary.BigEndian.Uint32(data[0:4])
				haveHdr = true
			}
		case nfqaMark:
			if len(data) >= 4 {
				pkt.Mark = binary.BigEndian.Uint32(data[0:4])
			}
		case nfqaPayload:
			pkt.Payload = data
		case nfqaUID:
			if len(data) >= 4 {
				pkt.UID = binary.BigEndian.Uint32(data[0:4])
				pkt.HasUID = true
			}
		}
		pad := (attrLen + 3) &^ 3
		if pad > len(attrs) {
			break
		}
		attrs = attrs[pad:]
	}
	if !haveHdr {
		return nfPacket{}, false
	}
	return pkt, true
}
