package tproxy

import "github.com/Ccmra404/AdBlock-Pro/core/abp-dns/internal/sockdiag"

// SockDiagResult is kept as an alias so existing tproxy callers and tests keep
// compiling; the INET_DIAG implementation lives in internal/sockdiag.
type SockDiagResult = sockdiag.SockDiagResult

// Wire constants shared by the netlink rule helpers and the original tests.
const (
	sockDiagByFamily    = sockdiag.SockDiagByFamily
	inetDiagMark        = sockdiag.InetDiagMark
	nlmsgDone           = sockdiag.NLMsgDone
	nlmsgError          = sockdiag.NLMsgError
	nlmsgHdrLen         = sockdiag.NLMsgHdrLen
	sockDiagReqLen      = sockdiag.SockDiagReqLen
	inetDiagMsgLen      = sockdiag.InetDiagMsgLen
	afInet              = sockdiag.AFInet
	afInet6             = sockdiag.AFInet6
	ipProtoTCP          = sockdiag.IPProtoTCP
	ipProtoUDP          = sockdiag.IPProtoUDP
	tcpStateEstablished = sockdiag.TCPStateEstablished
	tcpStateClose       = sockdiag.TCPStateClose
)
