// SPDX-License-Identifier: MIT
package device

import (
	"encoding/binary"
	"net/netip"
	"testing"
	"time"
)

func liveDNSName(s string) []byte {
	out := make([]byte, 0, len(s)+2)
	for _, label := range splitLabels(s) { out = append(out, byte(len(label))); out = append(out, label...) }
	return append(out, 0)
}
func splitLabels(s string) []string {
	var out []string
	for len(s)>0 { i:=0; for i<len(s)&&s[i]!='.' { i++ }; out=append(out,s[:i]); if i==len(s){break}; s=s[i+1:] }
	return out
}
func liveDNSPair() ([]byte, []byte) {
	name:=liveDNSName("youtube.com")
	q:=make([]byte,12); binary.BigEndian.PutUint16(q[0:2],0x1234); binary.BigEndian.PutUint16(q[2:4],0x0100); binary.BigEndian.PutUint16(q[4:6],1)
	q=append(q,name...); q=append(q,0,1,0,1)
	r:=append([]byte(nil),q...); binary.BigEndian.PutUint16(r[2:4],0x8180); binary.BigEndian.PutUint16(r[6:8],1)
	r=append(r,0xc0,0x0c,0,1,0,1,0,0,0,60,0,4,203,0,113,9)
	return q,r
}
func liveIPv4UDP(dst string) []byte {
	p:=make([]byte,20+8+12); p[0]=0x45; binary.BigEndian.PutUint16(p[2:4],uint16(len(p))); p[9]=17
	src:=netip.MustParseAddr("192.0.2.10").As4(); d:=netip.MustParseAddr(dst).As4()
	copy(p[12:16],src[:]); copy(p[16:20],d[:]); binary.BigEndian.PutUint16(p[20:22],53000); binary.BigEndian.PutUint16(p[22:24],443); binary.BigEndian.PutUint16(p[24:26],20)
	return p
}
func liveIPv4TCP(dst string, dstPort uint16) []byte {
	p := make([]byte, 40)
	p[0] = 0x45
	binary.BigEndian.PutUint16(p[2:4], uint16(len(p)))
	p[9] = 6
	src := netip.MustParseAddr("192.0.2.10").As4()
	d := netip.MustParseAddr(dst).As4()
	copy(p[12:16], src[:])
	copy(p[16:20], d[:])
	binary.BigEndian.PutUint16(p[20:22], 53000)
	binary.BigEndian.PutUint16(p[22:24], dstPort)
	p[32] = 0x50
	return p
}

func liveIPv6TCP(dst string, dstPort uint16) []byte {
	p := make([]byte, 60)
	p[0] = 0x60
	binary.BigEndian.PutUint16(p[4:6], 20)
	p[6] = 6
	src := netip.MustParseAddr("2001:db8::10").As16()
	d := netip.MustParseAddr(dst).As16()
	copy(p[8:24], src[:])
	copy(p[24:40], d[:])
	binary.BigEndian.PutUint16(p[40:42], 53000)
	binary.BigEndian.PutUint16(p[42:44], dstPort)
	p[52] = 0x50
	return p
}

func TestKSZLiveClassifierExcludesInternalDoHTransportFromUserClassification(t *testing.T) {
	classifier := &kszLiveClassifier{}
	now := time.Now()
	for _, tc := range []struct {
		name string
		packet []byte
	}{
		{name: "IPv4 DoH bootstrap", packet: liveIPv4TCP("1.1.1.1", 443)},
		{name: "IPv6 DoH bootstrap", packet: liveIPv6TCP("2606:4700:4700::1111", 443)},
	} {
		t.Run(tc.name, func(t *testing.T) {
			if decision, ok := classifier.classify(tc.packet, now); ok {
				t.Fatalf("internal resolver transport was classified as user traffic: %+v", decision)
			}
		})
	}
	for _, tc := range []struct {
		name string
		packet []byte
	}{
		{name: "same bootstrap on TCP/53", packet: liveIPv4TCP("1.1.1.1", 53)},
		{name: "same bootstrap on UDP/443", packet: liveIPv4UDP("1.1.1.1")},
		{name: "unrelated TCP/443", packet: liveIPv4TCP("203.0.113.9", 443)},
	} {
		t.Run(tc.name, func(t *testing.T) {
			if _, ok := classifier.classify(tc.packet, now); !ok {
				t.Fatal("ordinary traffic was incorrectly exempted from classification")
			}
		})
	}
}

func TestKSZLiveClassifierLearnsDNSAndClassifiesTUNFlow(t *testing.T) {
	c:=&kszLiveClassifier{}
	if err:=c.replaceCatalog([]kszLiveGeoIPRule{{prefix:netip.MustParsePrefix("203.0.113.0/24"),country:"RU"}}, []kszLiveGeoSiteRule{{tag:"video",domain:"youtube.com",matchType:"FULL"}}); err!=nil { t.Fatal(err) }
	q,r:=liveDNSPair(); c.learnDNSResponse(q,r,time.Now())
	d,ok:=c.classify(liveIPv4UDP("203.0.113.9"),time.Now())
	if !ok || d.hostname!="youtube.com" || d.country!="RU" || len(d.geoSiteTags)!=1 || d.route!="DIRECT" || d.reason!="COUNTRY_POLICY" || d.service!="youtube" {
		t.Fatalf("unexpected live classification: %+v ok=%v",d,ok)
	}
}
func TestKSZLiveClassifierDoesNotCacheZeroTTLAnswers(t *testing.T) {
	c := &kszLiveClassifier{}
	query, response := liveDNSPair()
	// The A record TTL is the four-byte field after owner, type and class.
	binary.BigEndian.PutUint32(response[35:39], 0)
	now := time.Unix(1_800_000_000, 0)
	c.learnDNSResponse(query, response, now)

	ip := netip.MustParseAddr("203.0.113.9")
	c.mu.RLock()
	_, cached := c.dns[ip]
	c.mu.RUnlock()
	if cached {
		t.Fatal("zero-TTL DNS answer was cached for route attribution")
	}
}

func TestKSZLiveClassifierUnknownFailsClosedToAWG(t *testing.T) {
	d,ok:=(&kszLiveClassifier{}).classify(liveIPv4UDP("198.51.100.8"),time.Now())
	if !ok || d.route!="AMNEZIA_WG" || d.reason!="UNKNOWN_SAFE_DEFAULT" { t.Fatalf("unexpected decision: %+v",d) }
}
func TestKSZLiveClassifierRejectsInvalidCatalogAtomically(t *testing.T) {
	c:=&kszLiveClassifier{}
	if err:=c.replaceCatalog([]kszLiveGeoIPRule{{prefix:netip.MustParsePrefix("203.0.113.0/24"),country:"RU"}},nil); err!=nil { t.Fatal(err) }
	if err:=c.replaceCatalog([]kszLiveGeoIPRule{{prefix:netip.MustParsePrefix("203.0.113.0/24"),country:"RUS"}},nil); err==nil { t.Fatal("accepted invalid country code") }
	d,ok:=c.classify(liveIPv4UDP("203.0.113.9"),time.Now()); if !ok || d.country!="RU" { t.Fatal("invalid catalog partially replaced active snapshot") }
}

func TestKSZLiveRouteCandidateNeverBypassesAWGWithoutForwarder(t *testing.T) {
	decision := kszLiveDecision{route: "DIRECT", reason: "COUNTRY_POLICY"}
	applied, reason := kszApplyLiveDecision(decision)
	if applied != "AMNEZIA_WG" || reason != "DIRECT_FORWARDER_NOT_READY" {
		t.Fatalf("DIRECT candidate escaped AWG safety gate: applied=%s reason=%s", applied, reason)
	}
	decision.route = "BLOCK"
	applied, reason = kszApplyLiveDecision(decision)
	if applied != "BLOCK" || reason != "PACKET_DROP_ENFORCED" {
		t.Fatalf("BLOCK candidate was not enforced at TUN egress: applied=%s reason=%s", applied, reason)
	}
	decision.route = "AMNEZIA_WG"
	applied, reason = kszApplyLiveDecision(decision)
	if applied != "AMNEZIA_WG" || reason != "AWG_TUN_PATH" {
		t.Fatalf("AWG decision was not preserved: applied=%s reason=%s", applied, reason)
	}
}

func TestKSZLiveRoutePolicyMatchesCorePrecedence(t *testing.T) {
	c := &kszLiveClassifier{}
	policy := defaultKSZLiveRoutePolicy()
	policy.geoSiteOverrides["video"] = "DIRECT"
	policy.serviceOverrides["youtube"] = "AMNEZIA_WG"
	if err := c.replaceRoutePolicy(policy); err != nil { t.Fatal(err) }
	if route, reason := c.routePolicy.decide("RU", []string{"video"}, "youtube"); route != "AMNEZIA_WG" || reason != "SERVICE_OVERRIDE" {
		t.Fatalf("service must win over GeoSite and country: %s %s", route, reason)
	}
	policy.serviceOverrides = map[string]string{}
	if err := c.replaceRoutePolicy(policy); err != nil { t.Fatal(err) }
	if route, reason := c.routePolicy.decide("RU", []string{"video"}, ""); route != "DIRECT" || reason != "GEOSITE_OVERRIDE" {
		t.Fatalf("GeoSite must win over country: %s %s", route, reason)
	}
	if route, reason := c.routePolicy.decide("RU", nil, ""); route != "DIRECT" || reason != "COUNTRY_POLICY" {
		t.Fatalf("default RU policy changed: %s %s", route, reason)
	}
	if route, reason := c.routePolicy.decide("", nil, ""); route != "AMNEZIA_WG" || reason != "UNKNOWN_SAFE_DEFAULT" {
		t.Fatalf("unknown destination must remain fail-closed: %s %s", route, reason)
	}
}

func TestKSZLiveRoutePolicyRejectsInvalidReplacementAtomically(t *testing.T) {
	c := &kszLiveClassifier{}
	valid := defaultKSZLiveRoutePolicy()
	valid.serviceOverrides["youtube"] = "AMNEZIA_WG"
	if err := c.replaceRoutePolicy(valid); err != nil { t.Fatal(err) }
	invalid := defaultKSZLiveRoutePolicy()
	invalid.geoSiteOverrides["../escape"] = "DIRECT"
	if err := c.replaceRoutePolicy(invalid); err == nil { t.Fatal("accepted invalid GeoSite policy key") }
	if route, reason := c.routePolicy.decide("RU", nil, "youtube"); route != "AMNEZIA_WG" || reason != "SERVICE_OVERRIDE" {
		t.Fatalf("invalid policy partially replaced active policy: %s %s", route, reason)
	}
}

func TestKSZLiveClassifierAppliesServiceOverrideToDNSAttributedFlow(t *testing.T) {
	c := &kszLiveClassifier{}
	if err := c.replaceCatalog(
		[]kszLiveGeoIPRule{{prefix: netip.MustParsePrefix("203.0.113.0/24"), country: "RU"}},
		[]kszLiveGeoSiteRule{{tag: "video", domain: "youtube.com", matchType: "FULL"}},
	); err != nil { t.Fatal(err) }
	policy := defaultKSZLiveRoutePolicy()
	policy.serviceOverrides["youtube"] = "AMNEZIA_WG"
	if err := c.replaceRoutePolicy(policy); err != nil { t.Fatal(err) }
	query, response := liveDNSPair()
	c.learnDNSResponse(query, response, time.Now())
	decision, ok := c.classify(liveIPv4UDP("203.0.113.9"), time.Now())
	if !ok || decision.hostname != "youtube.com" || decision.country != "RU" || decision.service != "youtube" ||
		decision.route != "AMNEZIA_WG" || decision.reason != "SERVICE_OVERRIDE" {
		t.Fatalf("service policy did not override DNS-attributed Russian flow: %+v ok=%v", decision, ok)
	}
}


func TestKSZInternalDoHBootstrapFlowIsExemptFromDirectClassification(t *testing.T) {
	packet := make([]byte, 40)
	packet[0] = 0x45
	binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
	packet[9] = 6
	copy(packet[12:16], []byte{10, 0, 0, 2})
	copy(packet[16:20], []byte{1, 1, 1, 1})
	binary.BigEndian.PutUint16(packet[20:22], 40000)
	binary.BigEndian.PutUint16(packet[22:24], 443)
	packet[32] = 0x50
	if !kszIsInternalDNSForwardingExemptPacket(packet) { t.Fatal("Cloudflare DoH bootstrap flow must remain on AWG") }
	copy(packet[16:20], []byte{8, 8, 8, 8})
	if !kszIsInternalDNSForwardingExemptPacket(packet) { t.Fatal("Google DoH bootstrap flow must remain on AWG") }
	copy(packet[16:20], []byte{9, 9, 9, 9})
	if kszIsInternalDNSForwardingExemptPacket(packet) { t.Fatal("unrelated TCP/443 flow was exempted") }
	binary.BigEndian.PutUint16(packet[22:24], 80)
	copy(packet[16:20], []byte{1, 1, 1, 1})
	if kszIsInternalDNSForwardingExemptPacket(packet) { t.Fatal("non-DoH port was exempted") }
}
