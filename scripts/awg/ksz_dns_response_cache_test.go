// SPDX-License-Identifier: MIT
package device

import (
	"encoding/binary"
	"testing"
	"time"
)

func cacheDNSPair(ttl uint32, rcode byte, withSOA bool) ([]byte,[]byte) {
	query:=append([]byte(nil),testKSZIPv4DNSQuery()[28:]...)
	response:=append([]byte(nil),query...)
	response[2]=0x81
	response[3]=rcode
	if rcode==0 && !withSOA {
		answer:=[]byte{0xc0,0x0c,0x00,0x01,0x00,0x01,0,0,0,0,0,4,192,0,2,1}
		binary.BigEndian.PutUint16(response[6:8],1)
		binary.BigEndian.PutUint32(answer[6:10],ttl)
		response=append(response,answer...)
	}
	if withSOA {
		// Owner is the queried name; SOA MNAME and RNAME are root labels.
		soa:=make([]byte,34) // compressed owner + fixed RR fields + 22-byte SOA RDATA
		soa[0],soa[1]=0xc0,0x0c
		binary.BigEndian.PutUint16(soa[2:4],6)
		binary.BigEndian.PutUint16(soa[4:6],1)
		binary.BigEndian.PutUint32(soa[6:10],ttl)
		binary.BigEndian.PutUint16(soa[10:12],22)
		soa[12],soa[13]=0,0 // MNAME and RNAME root labels
		binary.BigEndian.PutUint32(soa[30:34],ttl) // SOA MINIMUM
		binary.BigEndian.PutUint16(response[8:10],1)
		response=append(response,soa...)
	}
	return query,response
}

func TestKSZDNSCachePositiveTTLAndTransactionID(t *testing.T) {
	q,r:=cacheDNSPair(30,0,false)
	cache:=&kszDNSResponseCache{}
	now:=time.Now()
	if !cache.Put(q,r,now) { t.Fatal("positive response not cached") }
	q2:=append([]byte(nil),q...); q2[0],q2[1]=0xab,0xcd
	got,ok:=cache.Get(q2,now.Add(7*time.Second))
	if !ok { t.Fatal("fresh positive cache entry missed") }
	if got[0]!=0xab || got[1]!=0xcd { t.Fatal("client transaction ID not restored") }
	if ttl:=binary.BigEndian.Uint32(got[len(got)-10:len(got)-6]); ttl!=23 { t.Fatalf("remaining TTL=%d, want 23",ttl) }
	if _,ok:=cache.Get(q2,now.Add(31*time.Second)); ok { t.Fatal("expired positive entry served") }
}

func TestKSZDNSCacheNegativeRequiresSOAAndUsesMinimumTTL(t *testing.T) {
	q,r:=cacheDNSPair(45,3,true)
	cache:=&kszDNSResponseCache{}
	now:=time.Now()
	binary.BigEndian.PutUint32(r[49:53],20) // SOA MINIMUM is lower than the SOA RR TTL.
	if !cache.Put(q,r,now) { t.Fatal("SOA-backed NXDOMAIN not cached") }
	if _,ok:=cache.Get(q,now.Add(19*time.Second)); !ok { t.Fatal("negative entry expired before SOA MINIMUM") }
	if _,ok:=cache.Get(q,now.Add(21*time.Second)); ok { t.Fatal("negative entry outlived SOA MINIMUM") }
	qNodata,rNodata:=cacheDNSPair(45,0,true)
	if !cache.Put(qNodata,rNodata,now) { t.Fatal("SOA-backed NODATA not cached") }
	q2,r2:=cacheDNSPair(45,3,false)
	if cache.Put(q2,r2,now) { t.Fatal("negative response without SOA cached") }
}

func TestKSZDNSCacheDoesNotCacheTransientOrZeroTTL(t *testing.T) {
	cache:=&kszDNSResponseCache{}
	now:=time.Now()
	q,r:=cacheDNSPair(30,2,false)
	if cache.Put(q,r,now) { t.Fatal("SERVFAIL cached") }
	q,r=cacheDNSPair(0,0,false)
	if cache.Put(q,r,now) { t.Fatal("zero-TTL answer cached") }
}

func TestKSZDNSCacheBoundAndMonotonicExpiry(t *testing.T) {
	cache:=&kszDNSResponseCache{}
	now:=time.Now()
	for i:=0;i<kszDNSCacheMaxEntries+1;i++ {
		q,r:=cacheDNSPair(60,0,false)
		binary.BigEndian.PutUint16(q[15:17],uint16(i+1))
		binary.BigEndian.PutUint16(r[15:17],uint16(i+1))
		if !cache.Put(q,r,now.Add(time.Duration(i)*time.Millisecond)) { t.Fatalf("entry %d rejected",i) }
	}
	if len(cache.entries)!=kszDNSCacheMaxEntries { t.Fatalf("cache size=%d",len(cache.entries)) }
	q,r:=cacheDNSPair(60,0,false); _=r
	if _,ok:=cache.Get(q,now.Add(2*time.Hour)); ok { t.Fatal("expired entry served after clock advance") }
}

func TestKSZDNSCacheResetInvalidatesAllUnderlayScopedAnswers(t *testing.T) {
	cache := &kszDNSResponseCache{}
	now := time.Now()
	q1, r1 := cacheDNSPair(60, 0, false)
	q2, r2 := cacheDNSPair(60, 0, false)
	binary.BigEndian.PutUint16(q2[15:17], 28)
	binary.BigEndian.PutUint16(r2[15:17], 28)
	if !cache.Put(q1, r1, now) || !cache.Put(q2, r2, now) {
		t.Fatal("test responses were not cached")
	}
	cache.Reset()
	if len(cache.entries) != 0 { t.Fatalf("reset left %d entries", len(cache.entries)) }
	if _, ok := cache.Get(q1, now); ok { t.Fatal("pre-handover answer survived cache reset") }
	if _, ok := cache.Get(q2, now); ok { t.Fatal("second pre-handover answer survived cache reset") }
}
