// SPDX-License-Identifier: MIT
// Native per-flow classifier invoked directly by the existing AWG TUN reader.
// BLOCK is enforced at TUN egress; DIRECT remains fail-closed on AWG until a
// physical-network forwarder can prove bind, source, loop and handover safety.
package device

import (
	"encoding/binary"
	"errors"
	"net/netip"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
)

const (
	kszLiveDNSCacheMax = 8192
	kszLiveDNSCacheTTL = 24 * time.Hour
)

type kszLiveGeoIPRule struct {
	prefix netip.Prefix
	country string
	priority int
}

type kszLiveGeoSiteRule struct {
	tag string
	domain string
	matchType string
	priority int
	re *regexp.Regexp
}

type kszLiveGeoIPNode struct {
	child [2]*kszLiveGeoIPNode
	country string
	priority int
	hasValue bool
}

type kszLiveDNSBinding struct {
	hostname string
	expires time.Time
}

type kszLiveFlow struct {
	source netip.Addr
	destination netip.Addr
	protocol uint8
	sourcePort uint16
	destinationPort uint16
}

// kszIsInternalDNSForwardingExemptPacket keeps the resolver's own DoH
// TCP/443 sockets on the AWG peer path. These bootstrap IPs are shared by
// public resolver services, so all TCP/443 flows to them are conservatively
// excluded from DIRECT classification rather than guessing process ownership.
func kszIsInternalDNSForwardingExemptPacket(packet []byte) bool {
	flow, ok := kszParseLiveFlow(packet)
	return ok && flow.protocol == 6 && flow.destinationPort == 443 &&
		kszIsInternalDNSForwardingExempt(flow.destination, flow.destinationPort)
}

type kszLiveDecision struct {
	hostname string
	country string
	geoSiteTags []string
	service string
	route string
	reason string
	protocol uint8
	sourcePort uint16
	destinationPort uint16
}

func newKSZLiveClassifier() *kszLiveClassifier {
	return &kszLiveClassifier{dns: make(map[netip.Addr]kszLiveDNSBinding)}
}

func kszWireNameToHost(wire string) string {
	data := []byte(wire)
	labels := make([]string, 0, 8)
	for pos := 0; pos < len(data); {
		n := int(data[pos])
		pos++
		if n == 0 { break }
		if n > 63 || pos+n > len(data) { return "" }
		labels = append(labels, string(data[pos:pos+n]))
		pos += n
	}
	return strings.Join(labels, ".")
}

type kszLiveRoutePolicy struct {
	directCountries map[string]bool
	countryOverrides map[string]string
	geoSiteOverrides map[string]string
	serviceOverrides map[string]string
	unknownRoute string
}

func defaultKSZLiveRoutePolicy() kszLiveRoutePolicy {
	return kszLiveRoutePolicy{
		directCountries: map[string]bool{"RU": true},
		countryOverrides: make(map[string]string),
		geoSiteOverrides: make(map[string]string),
		serviceOverrides: make(map[string]string),
		unknownRoute: "AMNEZIA_WG",
	}
}

func validKSZRoute(route string) bool {
	return route == "DIRECT" || route == "AMNEZIA_WG" || route == "BLOCK"
}

func (p *kszLiveRoutePolicy) validate() error {
	if !validKSZRoute(p.unknownRoute) { return errors.New("KSZ_ROUTE_UNKNOWN_INVALID") }
	for country, route := range p.countryOverrides {
		if len(country) != 2 || country[0] < 'A' || country[0] > 'Z' || country[1] < 'A' || country[1] > 'Z' || !validKSZRoute(route) {
			return errors.New("KSZ_ROUTE_COUNTRY_POLICY_INVALID")
		}
	}
	for tag, route := range p.geoSiteOverrides {
		if tag != strings.ToLower(tag) || !regexp.MustCompile("^[a-z0-9][a-z0-9._-]{0,63}$").MatchString(tag) || !validKSZRoute(route) {
			return errors.New("KSZ_ROUTE_GEOSITE_POLICY_INVALID")
		}
	}
	for service, route := range p.serviceOverrides {
		if service == "" || service != strings.ToLower(service) || len(service) > 64 || !validKSZRoute(route) { return errors.New("KSZ_ROUTE_SERVICE_POLICY_INVALID") }
	}
	for country := range p.directCountries {
		if len(country) != 2 || country[0] < 'A' || country[0] > 'Z' || country[1] < 'A' || country[1] > 'Z' {
			return errors.New("KSZ_ROUTE_DIRECT_COUNTRY_INVALID")
		}
	}
	return nil
}

func (c *kszLiveClassifier) replaceRoutePolicy(candidate kszLiveRoutePolicy) error {
	if len(candidate.directCountries) > 300 || len(candidate.countryOverrides) > 300 || len(candidate.geoSiteOverrides) > 500000 || len(candidate.serviceOverrides) > 4096 {
		return errors.New("KSZ_ROUTE_POLICY_LIMIT")
	}
	copyPolicy := kszLiveRoutePolicy{
		directCountries: make(map[string]bool, len(candidate.directCountries)),
		countryOverrides: make(map[string]string, len(candidate.countryOverrides)),
		geoSiteOverrides: make(map[string]string, len(candidate.geoSiteOverrides)),
		serviceOverrides: make(map[string]string, len(candidate.serviceOverrides)),
		unknownRoute: candidate.unknownRoute,
	}
	for k,v := range candidate.directCountries { copyPolicy.directCountries[k] = v }
	for k,v := range candidate.countryOverrides { copyPolicy.countryOverrides[k] = v }
	for k,v := range candidate.geoSiteOverrides { copyPolicy.geoSiteOverrides[k] = v }
	for k,v := range candidate.serviceOverrides { copyPolicy.serviceOverrides[k] = v }
	if err := copyPolicy.validate(); err != nil { return err }
	c.mu.Lock()
	c.routePolicy = copyPolicy
	c.mu.Unlock()
	return nil
}

func (p kszLiveRoutePolicy) decide(country string, tags []string, service string) (string, string) {
	if route := p.serviceOverrides[service]; route != "" { return route, "SERVICE_OVERRIDE" }
	for _, tag := range tags { if route := p.geoSiteOverrides[tag]; route != "" { return route, "GEOSITE_OVERRIDE" } }
	if route := p.countryOverrides[country]; route != "" { return route, "COUNTRY_POLICY" }
	if country != "" {
		if p.directCountries[country] { return "DIRECT", "COUNTRY_POLICY" }
		return "AMNEZIA_WG", "COUNTRY_POLICY"
	}
	return p.unknownRoute, "UNKNOWN_SAFE_DEFAULT"
}

type kszLiveClassifier struct {
	mu sync.RWMutex
	geoIP4 *kszLiveGeoIPNode
	geoIP6 *kszLiveGeoIPNode
	geoSite []kszLiveGeoSiteRule
	dns map[netip.Addr]kszLiveDNSBinding
	routePolicy kszLiveRoutePolicy
}

// replaceCatalog validates a complete candidate before atomically publishing it.
// Callers must provide a versioned, integrity-checked catalog from the Android
// control plane; an empty catalog deliberately leaves country as UNKNOWN.
func (c *kszLiveClassifier) replaceCatalog(geoIP []kszLiveGeoIPRule, geoSite []kszLiveGeoSiteRule) error {
	if len(geoIP) > 500000 || len(geoSite) > 500000 {
		return errors.New("KSZ_GEO_CATALOG_LIMIT")
	}
	ipRoot4, ipRoot6 := &kszLiveGeoIPNode{}, &kszLiveGeoIPNode{}
	for _, rule := range geoIP {
		if !rule.prefix.IsValid() || len(rule.country) != 2 || rule.country[0] < 'A' || rule.country[0] > 'Z' || rule.country[1] < 'A' || rule.country[1] > 'Z' {
			return errors.New("KSZ_GEOIP_RULE_INVALID")
		}
		prefix := rule.prefix.Masked()
		root := ipRoot6
		if prefix.Addr().Is4() { root = ipRoot4 }
		insertKSZGeoIP(root, prefix, rule.country, rule.priority)
	}
	siteCopy := append([]kszLiveGeoSiteRule(nil), geoSite...)
	for i := range siteCopy {
		r := &siteCopy[i]
		r.tag = strings.ToLower(strings.TrimSpace(r.tag))
		r.domain = strings.ToLower(strings.TrimSpace(strings.TrimSuffix(r.domain, ".")))
		if r.tag == "" || r.domain == "" || len(r.tag) > 64 || len(r.domain) > 253 {
			return errors.New("KSZ_GEOSITE_RULE_INVALID")
		}
		switch r.matchType {
		case "FULL", "DOMAIN", "KEYWORD":
		case "REGEX":
			compiled, err := regexp.Compile(r.domain) // Go regexp uses RE2; no backtracking explosion.
			if err != nil { return errors.New("KSZ_GEOSITE_REGEX_INVALID") }
			r.re = compiled
		default:
			return errors.New("KSZ_GEOSITE_MATCH_TYPE_INVALID")
		}
	}
	sort.SliceStable(siteCopy, func(i, j int) bool { return siteCopy[i].priority > siteCopy[j].priority })
	c.mu.Lock()
	c.geoIP4, c.geoIP6, c.geoSite = ipRoot4, ipRoot6, siteCopy
	if c.dns == nil { c.dns = make(map[netip.Addr]kszLiveDNSBinding) }
	c.mu.Unlock()
	return nil
}

func insertKSZGeoIP(root *kszLiveGeoIPNode, prefix netip.Prefix, country string, priority int) {
	node := root
	addr := prefix.Addr()
	for bit := 0; bit < prefix.Bits(); bit++ {
		value := 0
		if addr.Is4() {
			bytes := addr.As4()
			value = int((bytes[bit/8] >> uint(7-bit%8)) & 1)
		} else {
			bytes := addr.As16()
			value = int((bytes[bit/8] >> uint(7-bit%8)) & 1)
		}
		if node.child[value] == nil { node.child[value] = &kszLiveGeoIPNode{} }
		node = node.child[value]
	}
	if !node.hasValue || priority > node.priority {
		node.country, node.priority, node.hasValue = country, priority, true
	}
}

func lookupKSZGeoIP(root4, root6 *kszLiveGeoIPNode, addr netip.Addr) string {
	if !addr.IsValid() { return "" }
	addr = addr.Unmap()
	node := root6
	var bytes []byte
	if addr.Is4() {
		node = root4
		v := addr.As4()
		bytes = v[:]
	} else {
		v := addr.As16()
		bytes = v[:]
	}
	if node == nil { return "" }
	best := ""
	if node.hasValue { best = node.country }
	maxBits := len(bytes)*8
	for bit := 0; bit < maxBits; bit++ {
		value := int((bytes[bit/8] >> uint(7-bit%8)) & 1)
		node = node.child[value]
		if node == nil { break }
		if node.hasValue { best = node.country }
	}
	return best
}

func (c *kszLiveClassifier) learnDNSResponse(query, response []byte, now time.Time) {
	if c == nil || !kszValidateDNSResponse(query, response) { return }
	questions, pos, ok := kszDNSQuestions(response)
	if !ok || len(questions) == 0 { return }
	questionName := kszWireNameToHost(questions[0].name)
	answerCount := int(binary.BigEndian.Uint16(response[6:8]))
	learned := make(map[netip.Addr]kszLiveDNSBinding)
	for i := 0; i < answerCount; i++ {
		next, owner, valid := kszDNSName(response, pos)
		if !valid || next+10 > len(response) { return }
		rrType := binary.BigEndian.Uint16(response[next:next+2])
		rrClass := binary.BigEndian.Uint16(response[next+2:next+4])
		ttl := time.Duration(binary.BigEndian.Uint32(response[next+4:next+8])) * time.Second
		rdLen := int(binary.BigEndian.Uint16(response[next+8:next+10]))
		rdata := next + 10
		if rdLen > len(response)-rdata { return }
		if rrClass == 1 && ((rrType == 1 && rdLen == 4) || (rrType == 28 && rdLen == 16)) {
			ip, validIP := netip.AddrFromSlice(response[rdata:rdata+rdLen])
			if validIP {
				host := kszWireNameToHost(owner)
				if host == "" { host = questionName }
				// DNS TTL=0 explicitly forbids caching. Do not invent a
				// one-second lifetime: stale DNS attribution can select the
				// wrong route after an address is reassigned.
				if ttl == 0 { 
					pos = rdata + rdLen
					continue
				}
				if ttl > kszLiveDNSCacheTTL { ttl = kszLiveDNSCacheTTL }
				learned[ip.Unmap()] = kszLiveDNSBinding{hostname: host, expires: now.Add(ttl)}
			}
		}
		pos = rdata + rdLen
	}
	if len(learned) == 0 { return }
	c.mu.Lock()
	if c.dns == nil { c.dns = make(map[netip.Addr]kszLiveDNSBinding) }
	for ip, binding := range c.dns {
		if !binding.expires.After(now) { delete(c.dns, ip) }
	}
	for ip, binding := range learned {
		if _, exists := c.dns[ip]; !exists && len(c.dns) >= kszLiveDNSCacheMax {
			// Bounded deterministic eviction: remove the earliest expiry.
			var oldestIP netip.Addr
			var oldest time.Time
			for candidate, current := range c.dns {
				if oldest.IsZero() || current.expires.Before(oldest) { oldestIP, oldest = candidate, current.expires }
			}
			delete(c.dns, oldestIP)
		}
		c.dns[ip] = binding
	}
	c.mu.Unlock()
}

func kszParseLiveFlow(packet []byte) (kszLiveFlow, bool) {
	var out kszLiveFlow
	if len(packet) < 1 { return out, false }
	version := packet[0] >> 4
	var offset, end int
	switch version {
	case 4:
		if len(packet) < 20 { return out, false }
		offset = int(packet[0]&15) * 4
		end = int(binary.BigEndian.Uint16(packet[2:4]))
		if offset < 20 || end < offset || end > len(packet) || binary.BigEndian.Uint16(packet[6:8])&0x3fff != 0 { return out, false }
		var ok bool
		out.source, ok = netip.AddrFromSlice(packet[12:16]); if !ok { return out, false }
		out.destination, ok = netip.AddrFromSlice(packet[16:20]); if !ok { return out, false }
		out.protocol = packet[9]
	case 6:
		if len(packet) < 40 { return out, false }
		end = 40 + int(binary.BigEndian.Uint16(packet[4:6]))
		if end > len(packet) { return out, false }
		out.source, _ = netip.AddrFromSlice(packet[8:24])
		out.destination, _ = netip.AddrFromSlice(packet[24:40])
		next := packet[6]
		offset = 40
		for hops := 0; hops < 8 && (next == 0 || next == 43 || next == 44 || next == 51 || next == 60); hops++ {
			if offset+2 > end { return out, false }
			length := 0
			switch next {
			case 44:
				if offset+8 > end || binary.BigEndian.Uint16(packet[offset+2:offset+4])&0xfff9 != 0 { return out, false }
				length = 8
			case 51: length = (int(packet[offset+1])+2)*4
			default: length = (int(packet[offset+1])+1)*8
			}
			if length < 8 || offset+length > end { return out, false }
			next, offset = packet[offset], offset+length
		}
		if next == 0 || next == 43 || next == 44 || next == 51 || next == 60 { return out, false }
		out.protocol = next
	default:
		return out, false
	}
	out.source, out.destination = out.source.Unmap(), out.destination.Unmap()
	if out.protocol == 6 {
		if offset+20 > end { return out, false }
		h := int(packet[offset+12]>>4)*4
		if h < 20 || offset+h > end { return out, false }
		out.sourcePort = binary.BigEndian.Uint16(packet[offset:offset+2])
		out.destinationPort = binary.BigEndian.Uint16(packet[offset+2:offset+4])
	} else if out.protocol == 17 {
		if offset+8 > end { return out, false }
		n := int(binary.BigEndian.Uint16(packet[offset+4:offset+6]))
		if n < 8 || offset+n > end { return out, false }
		out.sourcePort = binary.BigEndian.Uint16(packet[offset:offset+2])
		out.destinationPort = binary.BigEndian.Uint16(packet[offset+2:offset+4])
	}
	return out, true
}

func kszServiceForHost(host string) string {
	switch {
	case host == "youtube.com" || strings.HasSuffix(host, ".youtube.com") || strings.HasSuffix(host, ".googlevideo.com"): return "youtube"
	case host == "discord.com" || strings.HasSuffix(host, ".discord.com") || strings.HasSuffix(host, ".discordapp.net"): return "discord"
	case host == "telegram.org" || strings.HasSuffix(host, ".telegram.org") || host == "t.me" || strings.HasSuffix(host, ".t.me"): return "telegram"
	default: return ""
	}
}

func (c *kszLiveClassifier) classify(packet []byte, now time.Time) (kszLiveDecision, bool) {
	flow, ok := kszParseLiveFlow(packet)
	if !ok { return kszLiveDecision{}, false }
	// KSZ's own DoH resolver transport must not be reclassified as user traffic.
	// Keep the exact bootstrap TCP/443 exemption conservative because endpoints may be shared.
	if flow.protocol == 6 && kszIsInternalDNSForwardingExempt(flow.destination, flow.destinationPort) {
		return kszLiveDecision{}, false
	}
	d := kszLiveDecision{protocol: flow.protocol, sourcePort: flow.sourcePort, destinationPort: flow.destinationPort, route: "AMNEZIA_WG", reason: "UNKNOWN_SAFE_DEFAULT"}
	if c == nil { return d, true }
	c.mu.RLock()
	binding, hasDNS := c.dns[flow.destination]
	if hasDNS && binding.expires.After(now) { d.hostname = binding.hostname }
	d.country = lookupKSZGeoIP(c.geoIP4, c.geoIP6, flow.destination)
	for _, rule := range c.geoSite {
		matched := false
		switch rule.matchType {
		case "FULL": matched = d.hostname == rule.domain
		case "DOMAIN": matched = d.hostname == rule.domain || strings.HasSuffix(d.hostname, "."+rule.domain)
		case "KEYWORD": matched = strings.Contains(d.hostname, rule.domain)
		case "REGEX": matched = rule.re != nil && rule.re.MatchString(d.hostname)
		}
		if matched { d.geoSiteTags = append(d.geoSiteTags, rule.tag) }
	}
	policy := c.routePolicy
	c.mu.RUnlock()
	d.service = kszServiceForHost(d.hostname)
	if policy.unknownRoute == "" { policy = defaultKSZLiveRoutePolicy() }
	d.route, d.reason = policy.decide(d.country, d.geoSiteTags, d.service)
	return d, true
}

// kszApplyLiveDecision enforces BLOCK at the TUN egress boundary. DIRECT
// remains on AWG until the physical-network forwarder is fully implemented.
func kszApplyLiveDecision(decision kszLiveDecision) (string, string) {
	switch decision.route {
	case "DIRECT":
		return "AMNEZIA_WG", "DIRECT_FORWARDER_NOT_READY"
	case "BLOCK":
		return "BLOCK", "PACKET_DROP_ENFORCED"
	default:
		return "AMNEZIA_WG", "AWG_TUN_PATH"
	}
}
