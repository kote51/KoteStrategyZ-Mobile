// SPDX-License-Identifier: MIT
package device

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/netip"
	"strings"
)

// The Android control plane sends an envelope containing an exact JSON payload
// and its SHA-256. The digest detects corruption; authenticity must be provided
// by the catalog-signature verifier before this API is called.
const (
	kszLiveCatalogWireVersion = 1
	kszLiveCatalogWireMaxBytes = 16 << 20
)

type kszLiveCatalogEnvelope struct {
	Version int             `json:"version"`
	SHA256  string          `json:"sha256"`
	Payload json.RawMessage `json:"payload"`
}

type kszLiveCatalogPayload struct {
	Revision  string                 `json:"revision"`
	GeoIP     []kszLiveCatalogGeoIP  `json:"geo_ip"`
	GeoSite   []kszLiveCatalogGeoSite `json:"geo_site"`
	RoutePolicy kszLiveCatalogPolicy `json:"route_policy"`
}

type kszLiveCatalogGeoIP struct {
	CIDR     string `json:"cidr"`
	Country  string `json:"country"`
	Priority int    `json:"priority"`
}

type kszLiveCatalogGeoSite struct {
	Tag       string `json:"tag"`
	Domain    string `json:"domain"`
	MatchType string `json:"match_type"`
	Priority  int    `json:"priority"`
}

type kszLiveCatalogPolicy struct {
	DirectCountries  map[string]bool   `json:"direct_countries"`
	CountryOverrides map[string]string `json:"country_overrides"`
	GeoSiteOverrides map[string]string `json:"geosite_overrides"`
	ServiceOverrides map[string]string `json:"service_overrides"`
	UnknownRoute     string            `json:"unknown_route"`
}

// KSZReplaceLiveCatalogSnapshot is the narrow Android/JNI entry point. The
// Android caller is responsible for authenticating the publisher signature
// before invoking it; this method validates integrity and atomically publishes.
func (device *Device) KSZReplaceLiveCatalogSnapshot(data []byte) error {
    if device == nil || device.kszClassifier == nil {
        return errors.New("KSZ_CATALOG_CLASSIFIER_UNAVAILABLE")
    }
    return device.kszClassifier.replaceSnapshotJSON(data)
}

// replaceSnapshotJSON validates the entire versioned snapshot off-lock, then
// publishes catalog and route policy together under one classifier lock.
func (c *kszLiveClassifier) replaceSnapshotJSON(data []byte) error {
	if c == nil { return errors.New("KSZ_CATALOG_CLASSIFIER_UNAVAILABLE") }
	if len(data) == 0 || len(data) > kszLiveCatalogWireMaxBytes {
		return errors.New("KSZ_CATALOG_WIRE_SIZE_INVALID")
	}
	var envelope kszLiveCatalogEnvelope
	decoder := json.NewDecoder(bytes.NewReader(data))
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(&envelope); err != nil { return fmt.Errorf("KSZ_CATALOG_ENVELOPE_INVALID: %w", err) }
	if err := decoder.Decode(&struct{}{}); err != io.EOF { return errors.New("KSZ_CATALOG_ENVELOPE_TRAILING_DATA") }
	if envelope.Version != kszLiveCatalogWireVersion { return errors.New("KSZ_CATALOG_WIRE_VERSION_UNSUPPORTED") }
	if len(envelope.Payload) == 0 || len(envelope.Payload) > kszLiveCatalogWireMaxBytes { return errors.New("KSZ_CATALOG_PAYLOAD_INVALID") }
	digest := sha256.Sum256(envelope.Payload)
	if !strings.EqualFold(envelope.SHA256, hex.EncodeToString(digest[:])) { return errors.New("KSZ_CATALOG_DIGEST_MISMATCH") }

	var payload kszLiveCatalogPayload
	payloadDecoder := json.NewDecoder(bytes.NewReader(envelope.Payload))
	payloadDecoder.DisallowUnknownFields()
	if err := payloadDecoder.Decode(&payload); err != nil { return fmt.Errorf("KSZ_CATALOG_PAYLOAD_INVALID: %w", err) }
	if err := payloadDecoder.Decode(&struct{}{}); err != io.EOF { return errors.New("KSZ_CATALOG_PAYLOAD_TRAILING_DATA") }
	if strings.TrimSpace(payload.Revision) == "" || len(payload.Revision) > 128 {
		return errors.New("KSZ_CATALOG_REVISION_INVALID")
	}
	if len(payload.GeoIP) > 500000 || len(payload.GeoSite) > 500000 {
		return errors.New("KSZ_GEO_CATALOG_LIMIT")
	}
	geoIP := make([]kszLiveGeoIPRule, 0, len(payload.GeoIP))
	for _, record := range payload.GeoIP {
		prefix, err := netip.ParsePrefix(record.CIDR)
		if err != nil { return errors.New("KSZ_GEOIP_CIDR_INVALID") }
		geoIP = append(geoIP, kszLiveGeoIPRule{prefix: prefix, country: strings.ToUpper(record.Country), priority: record.Priority})
	}
	geoSite := make([]kszLiveGeoSiteRule, 0, len(payload.GeoSite))
	for _, record := range payload.GeoSite {
		geoSite = append(geoSite, kszLiveGeoSiteRule{tag: record.Tag, domain: record.Domain, matchType: strings.ToUpper(record.MatchType), priority: record.Priority})
	}
	candidatePolicy := kszLiveRoutePolicy{
		directCountries: payload.RoutePolicy.DirectCountries,
		countryOverrides: payload.RoutePolicy.CountryOverrides,
		geoSiteOverrides: payload.RoutePolicy.GeoSiteOverrides,
		serviceOverrides: payload.RoutePolicy.ServiceOverrides,
		unknownRoute: payload.RoutePolicy.UnknownRoute,
	}
	if candidatePolicy.directCountries == nil { candidatePolicy.directCountries = map[string]bool{} }
	if candidatePolicy.countryOverrides == nil { candidatePolicy.countryOverrides = map[string]string{} }
	if candidatePolicy.geoSiteOverrides == nil { candidatePolicy.geoSiteOverrides = map[string]string{} }
	if candidatePolicy.serviceOverrides == nil { candidatePolicy.serviceOverrides = map[string]string{} }

	// Build and validate an isolated candidate. Nothing active is mutated on error.
	candidate := newKSZLiveClassifier()
	if err := candidate.replaceCatalog(geoIP, geoSite); err != nil { return err }
	if err := candidate.replaceRoutePolicy(candidatePolicy); err != nil { return err }
	candidate.mu.RLock()
	ip4, ip6 := candidate.geoIP4, candidate.geoIP6
	sites := candidate.geoSite
	policy := candidate.routePolicy
	candidate.mu.RUnlock()

	c.mu.Lock()
	c.geoIP4, c.geoIP6, c.geoSite, c.routePolicy = ip4, ip6, sites, policy
	c.mu.Unlock()
	return nil
}
