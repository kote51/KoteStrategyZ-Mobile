// SPDX-License-Identifier: MIT
// Bounded DNS response cache with RFC-style positive and SOA-backed negative TTLs.
package device

import (
	"encoding/binary"
	"sync"
	"time"
)

const (
	kszDNSCacheMaxEntries = 512
	kszDNSCacheMaxTTL = 24 * time.Hour
)

type kszDNSCacheEntry struct {
	response []byte
	storedAt time.Time
	expiresAt time.Time
	ttlOffsets []int
}

type kszDNSResponseCache struct {
	mu sync.Mutex
	entries map[string]kszDNSCacheEntry
}

// kszDNSCacheKey preserves the complete query semantics while ignoring the
// transaction ID, which is regenerated for each client response.
func kszDNSCacheKey(query []byte) string {
	if len(query) < 12 { return "" }
	key := append([]byte(nil), query...)
	key[0], key[1] = 0, 0
	return string(key)
}

func kszDNSResponseTTL(response []byte) (time.Duration, []int, bool) {
	if len(response) < 12 || response[2]&0x80 == 0 || response[2]&0x02 != 0 { return 0, nil, false }
	rcode := response[3] & 0x0f
	if rcode != 0 && rcode != 3 { return 0, nil, false } // Never cache SERVFAIL, REFUSED, or transient errors.
	qd := int(binary.BigEndian.Uint16(response[4:6]))
	an := int(binary.BigEndian.Uint16(response[6:8]))
	ns := int(binary.BigEndian.Uint16(response[8:10]))
	ar := int(binary.BigEndian.Uint16(response[10:12]))
	if qd < 1 || qd > 16 || an+ns+ar > 4096 { return 0, nil, false }
	pos := 12
	for i:=0;i<qd;i++ {
		next, _, ok := kszDNSName(response,pos); if !ok || next+4>len(response) { return 0,nil,false }; pos=next+4
	}
	offsets:=make([]int,0,an+ns+ar)
	minPositive:=uint32(^uint32(0))
	negativeTTL:=uint32(^uint32(0))
	soaSeen:=false
	for section,count:=range []int{an,ns,ar} {
		for i:=0;i<count;i++ {
			next,_,ok:=kszDNSName(response,pos); if !ok || next+10>len(response) { return 0,nil,false }
			rrType:=binary.BigEndian.Uint16(response[next:next+2])
			ttlOffset:=next+4
			ttl:=binary.BigEndian.Uint32(response[ttlOffset:ttlOffset+4])
			rdlen:=int(binary.BigEndian.Uint16(response[next+8:next+10]))
			rdata:=next+10
			if rdlen<0 || rdata+rdlen>len(response) { return 0,nil,false }
			offsets=append(offsets,ttlOffset)
			if section==0 && ttl<minPositive { minPositive=ttl }
			if section==1 && rrType==6 { // SOA MINIMUM is the final 32-bit field in RDATA; negative TTL is min(SOA RR TTL, SOA MINIMUM).
				mnameEnd,_,ok:=kszDNSName(response,rdata); if !ok || mnameEnd>rdata+rdlen { return 0,nil,false }
				rnameEnd,_,ok:=kszDNSName(response,mnameEnd); if !ok || rnameEnd+20!=rdata+rdlen { return 0,nil,false }
				minimum:=binary.BigEndian.Uint32(response[rnameEnd+16:rnameEnd+20])
				candidate:=ttl; if minimum<candidate { candidate=minimum }
				if candidate<negativeTTL { negativeTTL=candidate }
				soaSeen=true
			}
			pos=rdata+rdlen
		}
	}
	var seconds uint32
	if rcode==3 || (rcode==0 && an==0) {
		if !soaSeen || negativeTTL==0 || negativeTTL==^uint32(0) { return 0,nil,false }
		seconds=negativeTTL
	} else {
		if an==0 || minPositive==0 || minPositive==^uint32(0) { return 0,nil,false }
		seconds=minPositive
	}
	ttl:=time.Duration(seconds)*time.Second
	if ttl>kszDNSCacheMaxTTL { ttl=kszDNSCacheMaxTTL }
	return ttl,offsets,true
}

func (c *kszDNSResponseCache) Get(query []byte, now time.Time) ([]byte,bool) {
	key:=kszDNSCacheKey(query); if key=="" || c==nil { return nil,false }
	c.mu.Lock(); defer c.mu.Unlock()
	entry,ok:=c.entries[key]
	if !ok { return nil,false }
	if !entry.expiresAt.After(now) { delete(c.entries,key); return nil,false }
	out:=append([]byte(nil),entry.response...)
	elapsedDuration:=now.Sub(entry.storedAt)
	if elapsedDuration < 0 { elapsedDuration = 0 }
	elapsed:=uint32(elapsedDuration/time.Second)
	for _,offset:=range entry.ttlOffsets {
		if offset<0 || offset+4>len(out) { delete(c.entries,key); return nil,false }
		ttl:=binary.BigEndian.Uint32(out[offset:offset+4])
		if elapsed>=ttl { binary.BigEndian.PutUint32(out[offset:offset+4],0) } else { binary.BigEndian.PutUint32(out[offset:offset+4],ttl-elapsed) }
	}
	out[0],out[1]=query[0],query[1]
	return out,true
}

func (c *kszDNSResponseCache) Put(query,response []byte,now time.Time) bool {
	key:=kszDNSCacheKey(query); if key=="" || c==nil || !kszValidateDNSResponse(query,response) { return false }
	ttl,offsets,ok:=kszDNSResponseTTL(response); if !ok || ttl<=0 { return false }
	entry:=kszDNSCacheEntry{response:append([]byte(nil),response...),storedAt:now,expiresAt:now.Add(ttl),ttlOffsets:offsets}
	c.mu.Lock(); defer c.mu.Unlock()
	if c.entries==nil { c.entries=make(map[string]kszDNSCacheEntry) }
	if _,exists:=c.entries[key]; !exists && len(c.entries)>=kszDNSCacheMaxEntries {
		var oldestKey string; var oldest time.Time
		for candidate,current:=range c.entries { if oldest.IsZero() || current.expiresAt.Before(oldest) { oldestKey,oldest=candidate,current.expiresAt } }
		delete(c.entries,oldestKey)
	}
	c.entries[key]=entry
	return true
}


// Reset discards every cached answer when the physical underlay generation
// changes. A DNS response learned on one network must not survive handover.
func (c *kszDNSResponseCache) Reset() {
	if c == nil { return }
	c.mu.Lock()
	c.entries = make(map[string]kszDNSCacheEntry)
	c.mu.Unlock()
}
