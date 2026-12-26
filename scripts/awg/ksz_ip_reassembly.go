// SPDX-License-Identifier: MIT
// Bounded IPv4/IPv6 fragment reassembly for the AWG TUN ingress path.
package device

import (
	"bytes"
	"encoding/binary"
	"sort"
	"time"
)

const (
	kszFragMaxDatagrams = 128
	kszFragMaxBytes = 1 << 20
	kszFragMaxParts = 64
	kszFragMaxPacket = 65535
	kszFragTTL = 15 * time.Second
)

type kszFragKey struct {
	version uint8
	src, dst [16]byte
	protocol uint8
	id uint32
}

type kszFragPart struct { start, end int; data []byte; more bool }

type kszFragEntry struct {
	key kszFragKey
	created, expires time.Time
	prefix []byte
	patchNextHeader int
	fragmentNext uint8
	parts []kszFragPart
	finalEnd int
	bytes int
}

type kszIPReassembler struct {
	entries map[kszFragKey]*kszFragEntry
	bytes int
}

type kszFragResult uint8
const (
	kszFragPass kszFragResult = iota
	kszFragHold
	kszFragComplete
	kszFragDrop
)

func newKSZIPReassembler() *kszIPReassembler {
	return &kszIPReassembler{entries: make(map[kszFragKey]*kszFragEntry)}
}

func (r *kszIPReassembler) remove(key kszFragKey) {
	if e := r.entries[key]; e != nil { r.bytes -= e.bytes; delete(r.entries, key) }
}
func (r *kszIPReassembler) prune(now time.Time) {
	for key, e := range r.entries { if !e.expires.After(now) { r.remove(key) } }
}
func (r *kszIPReassembler) add(key kszFragKey, prefix []byte, patch int, next uint8, start int, payload []byte, more bool, now time.Time) ([]byte, kszFragResult) {
	if start < 0 || len(payload) == 0 || start+len(payload) > kszFragMaxPacket || (more && len(payload)%8 != 0) {
		r.remove(key)
		return nil, kszFragDrop
	}
	end := start + len(payload)
	e := r.entries[key]
	if e == nil {
		if len(r.entries) >= kszFragMaxDatagrams || len(payload) > kszFragMaxBytes-r.bytes {
			return nil, kszFragDrop
		}
		e = &kszFragEntry{key: key, created: now, expires: now.Add(kszFragTTL), finalEnd: -1, patchNextHeader: patch, fragmentNext: next}
		r.entries[key] = e
	}
	if e.fragmentNext != next {
		r.remove(key)
		return nil, kszFragDrop
	}
	if start == 0 {
		if len(e.prefix) != 0 && !bytes.Equal(e.prefix, prefix) {
			r.remove(key)
			return nil, kszFragDrop
		}
		if len(e.prefix) == 0 {
			if e.bytes+len(prefix)+len(payload) > kszFragMaxPacket+256 || len(prefix) > kszFragMaxBytes-r.bytes {
				r.remove(key)
				return nil, kszFragDrop
			}
			e.prefix = append([]byte(nil), prefix...)
			e.patchNextHeader = patch
			e.bytes += len(prefix)
			r.bytes += len(prefix)
		}
	}
	// Detect duplicates and overlaps before enforcing the part count: an exact
	// retransmission must never evict a valid datagram at the limit.
	for _, old := range e.parts {
		if start == old.start && end == old.end && more == old.more && bytes.Equal(payload, old.data) {
			return nil, kszFragHold
		}
		if start < old.end && end > old.start {
			r.remove(key)
			return nil, kszFragDrop
		}
	}
	if len(e.parts) >= kszFragMaxParts {
		r.remove(key)
		return nil, kszFragDrop
	}
	if !more {
		if e.finalEnd >= 0 && e.finalEnd != end {
			r.remove(key)
			return nil, kszFragDrop
		}
		for _, old := range e.parts {
			if old.more && old.end >= end {
				r.remove(key)
				return nil, kszFragDrop
			}
		}
		e.finalEnd = end
	} else if e.finalEnd >= 0 && end >= e.finalEnd {
		r.remove(key)
		return nil, kszFragDrop
	}
	if e.bytes+len(payload) > kszFragMaxPacket+256 || len(payload) > kszFragMaxBytes-r.bytes {
		r.remove(key)
		return nil, kszFragDrop
	}
	part := kszFragPart{start: start, end: end, data: append([]byte(nil), payload...), more: more}
	e.parts = append(e.parts, part)
	e.bytes += len(payload)
	r.bytes += len(payload)
	if e.finalEnd < 0 || len(e.prefix) == 0 {
		return nil, kszFragHold
	}
	sort.Slice(e.parts, func(i, j int) bool { return e.parts[i].start < e.parts[j].start })
	cursor := 0
	for _, p := range e.parts {
		if p.start != cursor {
			return nil, kszFragHold
		}
		cursor = p.end
	}
	if cursor != e.finalEnd {
		return nil, kszFragHold
	}
	if len(e.prefix)+cursor > kszFragMaxPacket {
		r.remove(key)
		return nil, kszFragDrop
	}
	out := make([]byte, len(e.prefix)+cursor)
	copy(out, e.prefix)
	for _, p := range e.parts {
		copy(out[len(e.prefix)+p.start:], p.data)
	}
	r.remove(key)
	return out, kszFragComplete
}

func (r *kszIPReassembler) Process(packet []byte, now time.Time) ([]byte, kszFragResult) {
	if r==nil { return packet,kszFragPass }
	r.prune(now)
	if len(packet)<1 { return packet,kszFragPass }
	switch packet[0]>>4 {
	case 4: return r.processIPv4(packet,now)
	case 6: return r.processIPv6(packet,now)
	default: return packet,kszFragPass
	}
}

func (r *kszIPReassembler) processIPv4(p []byte, now time.Time) ([]byte,kszFragResult) {
	if len(p)<20 { return p,kszFragPass }
	h:=int(p[0]&15)*4
	total:=int(binary.BigEndian.Uint16(p[2:4]))
	if h<20 || h>60 || total<h || total>len(p) { return p,kszFragPass }
	flags:=binary.BigEndian.Uint16(p[6:8])
	offset:=int(flags&0x1fff)*8
	more:=flags&0x2000!=0
	if offset==0 && !more { return p[:total],kszFragPass }
	if flags&0x8000!=0 || flags&0x4000!=0 || (more && total==h) { return p,kszFragDrop }
	var key kszFragKey
	key.version=4; copy(key.src[:4],p[12:16]); copy(key.dst[:4],p[16:20]); key.protocol=p[9]; key.id=uint32(binary.BigEndian.Uint16(p[4:6]))
	header:=append([]byte(nil),p[:h]...)
	payload:=p[h:total]
	out,status:=r.add(key,header,0,p[9],offset,payload,more,now)
	if status==kszFragComplete {
		binary.BigEndian.PutUint16(out[2:4],uint16(len(out)))
		binary.BigEndian.PutUint16(out[6:8],0)
		out[10],out[11]=0,0
		binary.BigEndian.PutUint16(out[10:12],kszChecksum(out[:int(out[0]&15)*4]))
	}
	return out,status
}

func (r *kszIPReassembler) processIPv6(p []byte, now time.Time) ([]byte,kszFragResult) {
	if len(p)<40 { return p,kszFragPass }
	total:=40+int(binary.BigEndian.Uint16(p[4:6]))
	if total>len(p) { return p,kszFragPass }
	next,off,prev:=p[6],40,6
	for hops:=0;hops<16;hops++ {
		if next==44 {
			if off+8>total { return p,kszFragDrop }
			fnext:=p[off]
			field:=binary.BigEndian.Uint16(p[off+2:off+4])
			fragOffset:=int((field>>3)&0x1fff)*8
			more:=field&1!=0
			if field&0x0006!=0 || p[off+1]!=0 || (more && total-off-8==0) { return p,kszFragDrop }
			if fragOffset==0 && !more {
				// RFC 6946 atomic fragments are not part of a fragmented
				// datagram; remove the header so upper-layer parsers see
				// the same packet as an ordinary unfragmented IPv6 packet.
				out:=make([]byte,total-8)
				copy(out[:off],p[:off]); out[prev]=fnext
				copy(out[off:],p[off+8:total])
				binary.BigEndian.PutUint16(out[4:6],uint16(len(out)-40))
				return out,kszFragComplete
			}
			var key kszFragKey
			key.version=6; copy(key.src[:],p[8:24]); copy(key.dst[:],p[24:40]); key.protocol=fnext; key.id=binary.BigEndian.Uint32(p[off+4:off+8])
			prefix:=append([]byte(nil),p[:off]...)
			payload:=p[off+8:total]
			out,status:=r.add(key,prefix,prev,fnext,fragOffset,payload,more,now)
			if status==kszFragComplete {
				out[prev]=fnext
				binary.BigEndian.PutUint16(out[4:6],uint16(len(out)-40))
			}
			return out,status
		}
		var extLen int
		switch next {
		case 0,43,60:
			if off+2>total { return p,kszFragPass }
			extLen=(int(p[off+1])+1)*8
		case 51:
			if off+2>total { return p,kszFragPass }
			extLen=(int(p[off+1])+2)*4
		default:
			return p[:total],kszFragPass
		}
		if extLen<8 || off+extLen>total { return p,kszFragPass }
		prev=off; next=p[off]; off+=extLen
	}
	return p,kszFragPass
}
