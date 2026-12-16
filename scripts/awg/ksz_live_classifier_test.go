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
func TestKSZLiveClassifierLearnsDNSAndClassifiesTUNFlow(t *testing.T) {
	c:=&kszLiveClassifier{}
	if err:=c.replaceCatalog([]kszLiveGeoIPRule{{prefix:netip.MustParsePrefix("203.0.113.0/24"),country:"RU"}}, []kszLiveGeoSiteRule{{tag:"video",domain:"youtube.com",matchType:"FULL"}}); err!=nil { t.Fatal(err) }
	q,r:=liveDNSPair(); c.learnDNSResponse(q,r,time.Now())
	d,ok:=c.classify(liveIPv4UDP("203.0.113.9"),time.Now())
	if !ok || d.hostname!="youtube.com" || d.country!="RU" || len(d.geoSiteTags)!=1 || d.route!="DIRECT" || d.reason!="COUNTRY_POLICY" || d.service!="youtube" {
		t.Fatalf("unexpected live classification: %+v ok=%v",d,ok)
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
	if applied != "AMNEZIA_WG" || reason != "BLOCK_ENFORCEMENT_NOT_READY" {
		t.Fatalf("BLOCK candidate changed packet handling before block adapter exists: applied=%s reason=%s", applied, reason)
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
