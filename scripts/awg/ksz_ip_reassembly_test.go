// SPDX-License-Identifier: MIT
// These regression tests protect the bounded reassembly contract at AWG TUN ingress.
package device

import (
	"bytes"
	"encoding/binary"
	"testing"
	"time"
)

func ipv4Frag(id uint16, offset uint16, more bool, payload []byte) []byte {
	p:=make([]byte,20+len(payload)); p[0]=0x45
	binary.BigEndian.PutUint16(p[2:4],uint16(len(p)))
	binary.BigEndian.PutUint16(p[4:6],id)
	field:=offset&0x1fff; if more { field|=0x2000 }; binary.BigEndian.PutUint16(p[6:8],field)
	p[8]=64; p[9]=17; p[12]=10; p[15]=1; p[16]=10; p[19]=2
	copy(p[20:],payload); return p
}
func ipv6Frag(id uint32, offset uint16, more bool, payload []byte) []byte {
	p:=make([]byte,48+len(payload)); p[0]=0x60
	binary.BigEndian.PutUint16(p[4:6],uint16(len(p)-40)); p[6]=44; p[7]=64
	p[8]=0x20; p[23]=1; p[24]=0x20; p[39]=2
	p[40]=17; field:=offset<<3; if more { field|=1 }; binary.BigEndian.PutUint16(p[42:44],field)
	binary.BigEndian.PutUint32(p[44:48],id); copy(p[48:],payload); return p
}
func TestKSZIPv4ReassemblesOutOfOrder(t *testing.T) {
	r:=newKSZIPReassembler(); now:=time.Now()
	payload:=[]byte{0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15}
	if _,s:=r.Process(ipv4Frag(7,1,false,payload[8:]),now); s!=kszFragHold { t.Fatalf("last fragment status=%v",s) }
	out,s:=r.Process(ipv4Frag(7,0,true,payload[:8]),now)
	if s!=kszFragComplete { t.Fatalf("reassembly status=%v",s) }
	if len(out)!=36 || !bytes.Equal(out[20:],payload) { t.Fatalf("bad IPv4 reassembly: %x",out) }
	if binary.BigEndian.Uint16(out[6:8])!=0 || kszChecksum(out[:20])!=0 { t.Fatal("IPv4 flags/checksum not normalized") }
}
func TestKSZIPv6ReassemblesAndRemovesFragmentHeader(t *testing.T) {
	r:=newKSZIPReassembler(); now:=time.Now()
	payload:=[]byte{0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15}
	if _,s:=r.Process(ipv6Frag(99,1,false,payload[8:]),now); s!=kszFragHold { t.Fatalf("last fragment status=%v",s) }
	out,s:=r.Process(ipv6Frag(99,0,true,payload[:8]),now)
	if s!=kszFragComplete { t.Fatalf("reassembly status=%v",s) }
	if len(out)!=56 || out[6]!=17 || binary.BigEndian.Uint16(out[4:6])!=16 || !bytes.Equal(out[40:],payload) { t.Fatalf("bad IPv6 reassembly: %x",out) }
}
func TestKSZIPv4RejectsOverlappingFragments(t *testing.T) {
	r:=newKSZIPReassembler(); now:=time.Now()
	if _,s:=r.Process(ipv4Frag(8,0,true,make([]byte,16)),now); s!=kszFragHold { t.Fatalf("first status=%v",s) }
	if _,s:=r.Process(ipv4Frag(8,1,false,make([]byte,8)),now); s!=kszFragDrop { t.Fatalf("overlap status=%v",s) }
	if len(r.entries)!=0 || r.bytes!=0 { t.Fatal("overlapping datagram state was not discarded") }
}
func TestKSZIPv4PassesUnfragmentedPacket(t *testing.T) {
	r:=newKSZIPReassembler(); p:=ipv4Frag(1,0,false,[]byte{1,2,3,4})
	out,s:=r.Process(p,time.Now()); if s!=kszFragPass || !bytes.Equal(out,p) { t.Fatal("unfragmented packet changed") }
}

func TestKSZIPv6AtomicFragmentIsNormalized(t *testing.T) {
	r:=newKSZIPReassembler()
	p:=ipv6Frag(101,0,false,[]byte{1,2,3,4,5,6,7,8})
	out,s:=r.Process(p,time.Now())
	if s!=kszFragComplete || len(out)!=48 || out[6]!=17 || out[40]!=1 {
		t.Fatalf("atomic fragment was not normalized: status=%v packet=%x",s,out)
	}
	if binary.BigEndian.Uint16(out[4:6])!=8 { t.Fatal("IPv6 payload length was not updated") }
}

func TestKSZIPv6RejectsReservedFragmentFields(t *testing.T) {
	r:=newKSZIPReassembler()
	p:=ipv6Frag(102,0,true,make([]byte,8))
	p[41]=1
	if _,s:=r.Process(p,time.Now()); s!=kszFragDrop { t.Fatalf("reserved-field fragment status=%v",s) }
}
func TestKSZIPReassemblyExpiresIncompleteDatagrams(t *testing.T) {
	r:=newKSZIPReassembler()
	now:=time.Now()
	if _,s:=r.Process(ipv4Frag(103,0,true,make([]byte,8)),now); s!=kszFragHold { t.Fatalf("initial fragment status=%v",s) }
	_,_=r.Process(ipv4Frag(104,0,false,[]byte{1,2,3}),now.Add(kszFragTTL+time.Second))
	if len(r.entries)!=0 || r.bytes!=0 { t.Fatal("expired fragment state was retained") }
}


func TestKSZIPReassemblyIgnoresExactDuplicateWithoutChargingMemory(t *testing.T) {
	r := newKSZIPReassembler()
	now := time.Now()
	fragment := ipv4Frag(201, 0, true, []byte{0, 1, 2, 3, 4, 5, 6, 7})
	if _, status := r.Process(fragment, now); status != kszFragHold {
		t.Fatalf("first fragment status=%v", status)
	}
	before := r.bytes
	if _, status := r.Process(fragment, now.Add(time.Second)); status != kszFragHold {
		t.Fatalf("exact duplicate status=%v", status)
	}
	if r.bytes != before || len(r.entries) != 1 {
		t.Fatalf("duplicate changed accounting: bytes=%d want=%d entries=%d", r.bytes, before, len(r.entries))
	}
}

func TestKSZIPReassemblyDropsConflictingDuplicate(t *testing.T) {
	r := newKSZIPReassembler()
	now := time.Now()
	first := ipv4Frag(202, 0, true, []byte{0, 1, 2, 3, 4, 5, 6, 7})
	conflict := ipv4Frag(202, 0, true, []byte{7, 6, 5, 4, 3, 2, 1, 0})
	if _, status := r.Process(first, now); status != kszFragHold {
		t.Fatalf("first fragment status=%v", status)
	}
	if _, status := r.Process(conflict, now); status != kszFragDrop {
		t.Fatalf("conflicting duplicate status=%v", status)
	}
	if len(r.entries) != 0 || r.bytes != 0 {
		t.Fatal("conflicting duplicate state was not discarded")
	}
}

func TestKSZIPReassemblyEnforcesDatagramLimit(t *testing.T) {
	r := newKSZIPReassembler()
	now := time.Now()
	for i := 0; i < kszFragMaxDatagrams; i++ {
		p := ipv4Frag(uint16(300+i), 0, true, make([]byte, 8))
		if _, status := r.Process(p, now); status != kszFragHold {
			t.Fatalf("datagram %d status=%v", i, status)
		}
	}
	if len(r.entries) != kszFragMaxDatagrams {
		t.Fatalf("entries=%d want=%d", len(r.entries), kszFragMaxDatagrams)
	}
	if _, status := r.Process(ipv4Frag(999, 0, true, make([]byte, 8)), now); status != kszFragDrop {
		t.Fatalf("over-limit datagram status=%v", status)
	}
	if len(r.entries) != kszFragMaxDatagrams {
		t.Fatal("over-limit datagram evicted existing state")
	}
}

func TestKSZIPReassemblyEnforcesPartLimit(t *testing.T) {
	r := newKSZIPReassembler()
	now := time.Now()
	for i := 0; i < kszFragMaxParts; i++ {
		p := ipv4Frag(401, uint16(i), true, make([]byte, 8))
		if _, status := r.Process(p, now); status != kszFragHold {
			t.Fatalf("part %d status=%v", i, status)
		}
	}
	last := ipv4Frag(401, kszFragMaxParts, false, make([]byte, 8))
	if _, status := r.Process(last, now); status != kszFragDrop {
		t.Fatalf("part over limit status=%v", status)
	}
	if len(r.entries) != 0 || r.bytes != 0 {
		t.Fatal("over-limit fragment state was not discarded")
	}
}

func TestKSZIPReassemblyEnforcesGlobalByteLimit(t *testing.T) {
	r := newKSZIPReassembler()
	now := time.Now()
	// A maximum-sized IPv4 fragment payload must be a multiple of eight.
	payload := make([]byte, 65512)
	for i := 0; i < 16; i++ {
		p := ipv4Frag(uint16(500+i), 0, true, payload)
		if _, status := r.Process(p, now); status != kszFragHold {
			t.Fatalf("large datagram %d status=%v", i, status)
		}
	}
	if r.bytes != 16*(len(payload)+20) {
		t.Fatalf("charged bytes=%d want=%d", r.bytes, 16*len(payload)+20)
	}
	if _, status := r.Process(ipv4Frag(600, 0, true, payload), now); status != kszFragDrop {
		t.Fatalf("global byte-limit status=%v", status)
	}
	if len(r.entries) != 16 || r.bytes != 16*(len(payload)+20) {
		t.Fatal("global byte limit evicted existing fragment state")
	}
}

// Resource-limit coverage keeps the reassembler bounded under adversarial fragment input.


func TestKSZIPReassemblyPrefixMemoryCountsTowardGlobalLimit(t *testing.T) {
	r := newKSZIPReassembler()
	now := time.Now()
	prefix := make([]byte, 32*1024)
	accepted := 0
	for i := 0; i < kszFragMaxDatagrams; i++ {
		var key kszFragKey
		key.version = 6
		key.id = uint32(700 + i)
		_, status := r.add(key, prefix, 6, 17, 0, make([]byte, 8), true, now)
		if status == kszFragDrop {
			break
		}
		accepted++
	}
	if accepted >= 32 {
		t.Fatalf("oversized IPv6 prefixes escaped global memory budget: accepted=%d bytes=%d", accepted, r.bytes)
	}
	if r.bytes > kszFragMaxBytes {
		t.Fatalf("global memory accounting exceeded limit: %d", r.bytes)
	}
}

func TestKSZIPReassemblyExpiryIsAbsoluteNotRefreshed(t *testing.T) {
	r := newKSZIPReassembler()
	start := time.Now()
	fragment := ipv4Frag(801, 0, true, make([]byte, 8))
	for i := 0; i < 3; i++ {
		if _, status := r.Process(fragment, start.Add(time.Duration(i*5)*time.Second)); status != kszFragHold {
			t.Fatalf("fragment %d status=%v", i, status)
		}
	}
	_, _ = r.Process(ipv4Frag(802, 0, false, []byte{1}), start.Add(kszFragTTL+time.Second))
	if len(r.entries) != 0 || r.bytes != 0 {
		t.Fatalf("slow trickle kept expired datagram alive: entries=%d bytes=%d", len(r.entries), r.bytes)
	}
}

func TestKSZIPReassemblyAcceptsExactDuplicateAtPartLimit(t *testing.T) {
	r := newKSZIPReassembler()
	now := time.Now()
	var first []byte
	for i := 0; i < kszFragMaxParts; i++ {
		p := ipv4Frag(901, uint16(i), true, make([]byte, 8))
		if i == 0 { first = p }
		if _, status := r.Process(p, now); status != kszFragHold {
			t.Fatalf("part %d status=%v", i, status)
		}
	}
	if _, status := r.Process(first, now); status != kszFragHold {
		t.Fatalf("duplicate at part limit status=%v", status)
	}
	var retained *kszFragEntry
	for key, entry := range r.entries {
		if key.id == 901 {
			retained = entry
			break
		}
	}
	if len(r.entries) != 1 || retained == nil || len(retained.parts) != kszFragMaxParts {
		t.Fatal("duplicate at part limit damaged the existing datagram")
	}
}

func TestKSZIPReassemblyRejectsMoreFragmentBeyondFinalBoundary(t *testing.T) {
	r := newKSZIPReassembler()
	now := time.Now()
	if _, status := r.Process(ipv4Frag(902, 0, true, make([]byte, 8)), now); status != kszFragHold {
		t.Fatalf("initial fragment status=%v", status)
	}
	if _, status := r.Process(ipv4Frag(902, 2, false, make([]byte, 8)), now); status != kszFragHold {
		t.Fatalf("final fragment status=%v", status)
	}
	if _, status := r.Process(ipv4Frag(902, 3, true, make([]byte, 8)), now); status != kszFragDrop {
		t.Fatalf("fragment beyond final boundary status=%v", status)
	}
	if len(r.entries) != 0 || r.bytes != 0 {
		t.Fatal("contradictory fragment state was not discarded")
	}
}
