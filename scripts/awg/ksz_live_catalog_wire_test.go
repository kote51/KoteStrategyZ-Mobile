// SPDX-License-Identifier: MIT
package device

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net/netip"
	"testing"
	"time"
)

func liveWireEnvelope(t *testing.T, payload string) []byte {
	t.Helper()
	sum := sha256.Sum256([]byte(payload))
	data, err := json.Marshal(kszLiveCatalogEnvelope{
		Version: kszLiveCatalogWireVersion,
		SHA256: hex.EncodeToString(sum[:]),
		Payload: json.RawMessage(payload),
	})
	if err != nil { t.Fatal(err) }
	return data
}

func TestKSZLiveCatalogWirePublishesCatalogAndPolicyAtomically(t *testing.T) {
	c := newKSZLiveClassifier()
	payload := `{"revision":"test-1","geo_ip":[{"cidr":"203.0.113.0/24","country":"RU","priority":10}],"geo_site":[{"tag":"video","domain":"youtube.com","match_type":"FULL","priority":5}],"route_policy":{"direct_countries":{"RU":true},"country_overrides":{},"geosite_overrides":{"video":"DIRECT"},"service_overrides":{"youtube":"AMNEZIA_WG"},"unknown_route":"AMNEZIA_WG"}}`
	if err := c.replaceSnapshotJSON(liveWireEnvelope(t, payload)); err != nil { t.Fatal(err) }
	q, r := liveDNSPair()
	c.learnDNSResponse(q, r, time.Now())
	d, ok := c.classify(liveIPv4UDP("203.0.113.9"), time.Now())
	if !ok || d.country != "RU" || d.route != "AMNEZIA_WG" || d.reason != "SERVICE_OVERRIDE" {
		t.Fatalf("snapshot was not applied as expected: %+v ok=%v", d, ok)
	}
}

func TestKSZLiveCatalogWireRejectsBadDigestWithoutReplacingSnapshot(t *testing.T) {
	c := newKSZLiveClassifier()
	if err := c.replaceCatalog([]kszLiveGeoIPRule{{prefix: netip.MustParsePrefix("203.0.113.0/24"), country: "RU"}}, nil); err != nil { t.Fatal(err) }
	bad := []byte(`{"version":1,"sha256":"0000","payload":{"revision":"bad","geo_ip":[],"geo_site":[],"route_policy":{"unknown_route":"AMNEZIA_WG"}}}`)
	if err := c.replaceSnapshotJSON(bad); err == nil { t.Fatal("accepted invalid digest") }
	d, ok := c.classify(liveIPv4UDP("203.0.113.9"), time.Now())
	if !ok || d.country != "RU" { t.Fatalf("bad snapshot changed active catalog: %+v", d) }
}

func TestKSZLiveCatalogWireRejectsInvalidPolicyAtomically(t *testing.T) {
	c := newKSZLiveClassifier()
	payload := `{"revision":"bad-policy","geo_ip":[{"cidr":"203.0.113.0/24","country":"RU"}],"geo_site":[],"route_policy":{"direct_countries":{"RU":true},"country_overrides":{},"geosite_overrides":{},"service_overrides":{},"unknown_route":"PHYSICAL"}}`
	if err := c.replaceSnapshotJSON(liveWireEnvelope(t, payload)); err == nil { t.Fatal("accepted invalid route policy") }
	d, ok := c.classify(liveIPv4UDP("203.0.113.9"), time.Now())
	if !ok || d.country != "" || d.route != "AMNEZIA_WG" { t.Fatalf("invalid snapshot partially applied: %+v", d) }
}

func TestKSZLiveCatalogWireRejectsUnsupportedVersionAndOversize(t *testing.T) {
	c := newKSZLiveClassifier()
	if err := c.replaceSnapshotJSON([]byte(`{"version":2,"sha256":"00","payload":{}}`)); err == nil { t.Fatal("accepted unsupported version") }
	if err := c.replaceSnapshotJSON(make([]byte, kszLiveCatalogWireMaxBytes+1)); err == nil { t.Fatal("accepted oversized snapshot") }
}


func TestKSZLiveCatalogWireRejectsTrailingJSON(t *testing.T) {
	c := newKSZLiveClassifier()
	payload := `{"revision":"trailing","geo_ip":[],"geo_site":[],"route_policy":{"direct_countries":{},"country_overrides":{},"geosite_overrides":{},"service_overrides":{},"unknown_route":"AMNEZIA_WG"}}`
	valid := liveWireEnvelope(t, payload)
	if err := c.replaceSnapshotJSON(append(valid, []byte(` {}`)...)); err == nil {
		t.Fatal("accepted trailing envelope data")
	}
}
