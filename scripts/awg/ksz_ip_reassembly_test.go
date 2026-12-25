// SPDX-License-Identifier: MIT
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
