/*
 * KoteStrategyZ native per-service route classifier.
 *
 * The pinned hev-socks5-tunnel data plane calls this for DNS answers and
 * accepted TCP destinations. Unknown, expired, shared/ambiguous and UDP flows
 * stay on the existing shared SOCKS route.
 */
#include "ksz-route.h"

#include <arpa/inet.h>
#include <pthread.h>
#include <stdint.h>
#include <string.h>
#include <strings.h>
#include <time.h>
#include <netinet/in.h>

#define KSZ_DNS_CACHE_CAPACITY 4096
#define KSZ_DNS_TTL_MAX_SECONDS 600
#define KSZ_WORKER_COOLDOWN_SECONDS 30
#define DNS_HEADER_SIZE 12
#define DNS_TYPE_A 1
#define DNS_TYPE_CNAME 5
#define DNS_TYPE_AAAA 28
#define DNS_CLASS_IN 1

typedef enum {
    KSZ_SERVICE_UNKNOWN = 0,
    KSZ_SERVICE_YOUTUBE = 1,
    KSZ_SERVICE_DISCORD = 2,
    KSZ_SERVICE_TELEGRAM = 3,
    KSZ_SERVICE_AMBIGUOUS = 255
} KszService;

typedef struct {
    int family;
    unsigned char address[16];
    KszService service;
    time_t expires_at;
} KszDnsEntry;

static KszDnsEntry dns_entries[KSZ_DNS_CACHE_CAPACITY];
static pthread_mutex_t dns_mutex = PTHREAD_MUTEX_INITIALIZER;
static time_t worker_unavailable_until[3];
static int worker_forced_unavailable[3];

static int
domain_suffix(const char *host, const char *suffix)
{
    size_t host_len = strlen(host);
    size_t suffix_len = strlen(suffix);

    if (host_len < suffix_len)
        return 0;
    if (strcasecmp(host + host_len - suffix_len, suffix) != 0)
        return 0;
    return host_len == suffix_len || host[host_len - suffix_len - 1] == '.';
}

static KszService
classify_domain(const char *host)
{
    static const char *youtube_domains[] = {
        "youtube.com", "youtu.be", "youtube-nocookie.com",
        "googlevideo.com", "ytimg.com", "youtubei.googleapis.com"
    };
    static const char *discord_domains[] = {
        "discord.com", "discordapp.com", "discord.gg",
        "discord.media", "discordapp.net"
    };
    static const char *telegram_domains[] = {
        "telegram.org", "t.me", "telegram.me", "telegram.dog",
        "telegra.ph", "tdesktop.com", "tg.dev"
    };
    size_t i;

    for (i = 0; i < sizeof(youtube_domains) / sizeof(youtube_domains[0]); i++)
        if (domain_suffix(host, youtube_domains[i]))
            return KSZ_SERVICE_YOUTUBE;
    for (i = 0; i < sizeof(discord_domains) / sizeof(discord_domains[0]); i++)
        if (domain_suffix(host, discord_domains[i]))
            return KSZ_SERVICE_DISCORD;
    for (i = 0; i < sizeof(telegram_domains) / sizeof(telegram_domains[0]); i++)
        if (domain_suffix(host, telegram_domains[i]))
            return KSZ_SERVICE_TELEGRAM;
    return KSZ_SERVICE_UNKNOWN;
}

/* Decode a DNS name, including RFC 1035 compression pointers. */
static int
dns_read_name(const unsigned char *msg, size_t len, size_t *offset,
              char *out, size_t out_size)
{
    size_t pos = *offset;
    size_t resume = 0;
    size_t written = 0;
    unsigned int jumps = 0;
    int jumped = 0;

    if (!msg || !offset || !out || out_size < 2 || pos >= len)
        return -1;

    while (pos < len && jumps++ < 128) {
        unsigned int label = msg[pos++];

        if ((label & 0xc0U) == 0xc0U) {
            size_t pointer;
            if (pos >= len)
                return -1;
            pointer = ((size_t)(label & 0x3fU) << 8) | msg[pos++];
            if (pointer >= len)
                return -1;
            if (!jumped) {
                resume = pos;
                jumped = 1;
            }
            pos = pointer;
            continue;
        }
        if (label & 0xc0U)
            return -1;
        if (label == 0) {
            if (!jumped)
                resume = pos;
            if (written == 0) {
                if (out_size < 2)
                    return -1;
                out[written++] = '.';
            }
            out[written] = '\0';
            *offset = resume;
            return 0;
        }
        if (label > 63 || pos + label > len)
            return -1;
        if (written && written + 1 >= out_size)
            return -1;
        if (written)
            out[written++] = '.';
        if (written + label >= out_size)
            return -1;
        while (label--) {
            unsigned char ch = msg[pos++];
            if (ch <= 0x20U || ch >= 0x7fU || ch == '.')
                return -1;
            if (ch >= 'A' && ch <= 'Z')
                ch = (unsigned char)(ch - 'A' + 'a');
            out[written++] = (char)ch;
        }
    }
    return -1;
}

static void
cache_address(int family, const unsigned char *address, KszService service,
              uint32_t ttl)
{
    size_t i;
    size_t free_slot = KSZ_DNS_CACHE_CAPACITY;
    size_t oldest_slot = 0;
    time_t oldest_expiry = 0;
    int have_oldest = 0;
    time_t now = time(NULL);
    time_t expires;

    if (service == KSZ_SERVICE_AMBIGUOUS || !address || ttl == 0)
        return;
    if (ttl > KSZ_DNS_TTL_MAX_SECONDS)
        ttl = KSZ_DNS_TTL_MAX_SECONDS;
    expires = now + (time_t)ttl;

    pthread_mutex_lock(&dns_mutex);
    for (i = 0; i < KSZ_DNS_CACHE_CAPACITY; i++) {
        KszDnsEntry *entry = &dns_entries[i];
        if (entry->expires_at <= now) {
            if (free_slot == KSZ_DNS_CACHE_CAPACITY)
                free_slot = i;
            continue;
        }
        if (entry->family == family &&
            memcmp(entry->address, address, family == AF_INET ? 4 : 16) == 0) {
            if (entry->service != service)
                entry->service = KSZ_SERVICE_AMBIGUOUS;
            if (entry->expires_at < expires)
                entry->expires_at = expires;
            pthread_mutex_unlock(&dns_mutex);
            return;
        }
        if (!have_oldest || entry->expires_at < oldest_expiry) {
            oldest_slot = i;
            oldest_expiry = entry->expires_at;
            have_oldest = 1;
        }
    }

    i = free_slot != KSZ_DNS_CACHE_CAPACITY ? free_slot : oldest_slot;
    memset(&dns_entries[i], 0, sizeof(dns_entries[i]));
    dns_entries[i].family = family;
    memcpy(dns_entries[i].address, address, family == AF_INET ? 4 : 16);
    dns_entries[i].service = service;
    dns_entries[i].expires_at = expires;
    pthread_mutex_unlock(&dns_mutex);
}

typedef struct {
    size_t owner_offset;
    size_t rdata_offset;
    unsigned int type;
    unsigned int klass;
    unsigned int ttl;
    unsigned int rdlength;
} KszDnsRecord;

static int
dns_chain_index(char chain[][256], unsigned int count, const char *name)
{
    unsigned int i;
    for (i = 0; i < count; i++)
        if (strcmp(chain[i], name) == 0)
            return (int)i;
    return -1;
}

int
ksz_route_dns_response(const unsigned char *msg, size_t len)
{
    KszDnsRecord records[256];
    char chain[16][256];
    uint32_t chain_ttl[16];
    unsigned int qdcount, ancount, i, chain_count = 1;
    unsigned int flags;
    size_t offset = DNS_HEADER_SIZE;
    char qname[256];
    KszService service;
    int learned = 0;

    if (!msg || len < DNS_HEADER_SIZE)
        return 0;
    flags = ((unsigned int)msg[2] << 8) | msg[3];
    if (!(flags & 0x8000U) || (flags & 0x000fU) != 0)
        return 0;
    qdcount = ((unsigned int)msg[4] << 8) | msg[5];
    ancount = ((unsigned int)msg[6] << 8) | msg[7];
    if (qdcount != 1 || ancount == 0 || ancount > 256)
        return 0;

    if (dns_read_name(msg, len, &offset, qname, sizeof(qname)) < 0 ||
        offset + 4 > len)
        return 0;
    offset += 4; /* qtype + qclass */

    service = classify_domain(qname);
    strncpy(chain[0], qname, sizeof(chain[0]) - 1);
    chain[0][sizeof(chain[0]) - 1] = '\0';
    chain_ttl[0] = KSZ_DNS_TTL_MAX_SECONDS;

    /* First parse and bounds-check every answer record. */
    for (i = 0; i < ancount; i++) {
        KszDnsRecord *record = &records[i];
        if (offset >= len)
            return 0;
        record->owner_offset = offset;
        {
            char owner[256];
            if (dns_read_name(msg, len, &offset, owner, sizeof(owner)) < 0 ||
                offset + 10 > len)
                return 0;
        }
        record->type = ((unsigned int)msg[offset] << 8) | msg[offset + 1];
        record->klass = ((unsigned int)msg[offset + 2] << 8) | msg[offset + 3];
        record->ttl = ((uint32_t)msg[offset + 4] << 24) |
                      ((uint32_t)msg[offset + 5] << 16) |
                      ((uint32_t)msg[offset + 6] << 8) | msg[offset + 7];
        record->rdlength = ((unsigned int)msg[offset + 8] << 8) | msg[offset + 9];
        offset += 10;
        record->rdata_offset = offset;
        if (offset + record->rdlength > len)
            return 0;
        offset += record->rdlength;
    }

    /* Follow only CNAMEs whose owner is already in the queried name's chain. */
    for (unsigned int pass = 0; pass < 16; pass++) {
        int changed = 0;
        for (i = 0; i < ancount; i++) {
            KszDnsRecord *record = &records[i];
            char owner[256], target[256];
            size_t owner_cursor = record->owner_offset;
            size_t target_cursor = record->rdata_offset;
            int parent;
            uint32_t ttl;

            if (record->klass != DNS_CLASS_IN || record->type != DNS_TYPE_CNAME)
                continue;
            if (dns_read_name(msg, len, &owner_cursor, owner, sizeof(owner)) < 0)
                continue;
            parent = dns_chain_index(chain, chain_count, owner);
            if (parent < 0)
                continue;
            if (dns_read_name(msg, len, &target_cursor, target, sizeof(target)) < 0 ||
                target_cursor != record->rdata_offset + record->rdlength)
                continue;
            ttl = chain_ttl[parent] < record->ttl ? chain_ttl[parent] : record->ttl;
            {
                int existing = dns_chain_index(chain, chain_count, target);
                if (existing >= 0) {
                    if (ttl < chain_ttl[existing]) {
                        chain_ttl[existing] = ttl;
                        changed = 1;
                    }
                } else if (chain_count < 16) {
                    strncpy(chain[chain_count], target, sizeof(chain[chain_count]) - 1);
                    chain[chain_count][sizeof(chain[chain_count]) - 1] = '\0';
                    chain_ttl[chain_count] = ttl;
                    chain_count++;
                    changed = 1;
                }
            }
        }
        if (!changed)
            break;
    }

    /* Only address records owned by the verified CNAME chain are attributed. */
    for (i = 0; i < ancount; i++) {
        KszDnsRecord *record = &records[i];
        char owner[256];
        size_t owner_cursor = record->owner_offset;
        int chain_index;
        uint32_t ttl;

        if (record->klass != DNS_CLASS_IN ||
            (record->type != DNS_TYPE_A && record->type != DNS_TYPE_AAAA))
            continue;
        if (dns_read_name(msg, len, &owner_cursor, owner, sizeof(owner)) < 0)
            continue;
        chain_index = dns_chain_index(chain, chain_count, owner);
        if (chain_index < 0)
            continue;
        ttl = chain_ttl[chain_index] < record->ttl
            ? chain_ttl[chain_index] : record->ttl;
        if (record->type == DNS_TYPE_A && record->rdlength == 4) {
            cache_address(AF_INET, msg + record->rdata_offset, service, ttl);
            learned++;
        } else if (record->type == DNS_TYPE_AAAA && record->rdlength == 16) {
            cache_address(AF_INET6, msg + record->rdata_offset, service, ttl);
            learned++;
        }
    }
    return learned;
}

int
ksz_route_dns_response_from(const struct sockaddr *source,
                            const unsigned char *message, size_t length)
{
    unsigned short port = 0;

    if (!source)
        return 0;
    if (source->sa_family == AF_INET) {
        const struct sockaddr_in *v4 = (const struct sockaddr_in *)source;
        port = ntohs(v4->sin_port);
    } else if (source->sa_family == AF_INET6) {
        const struct sockaddr_in6 *v6 = (const struct sockaddr_in6 *)source;
        port = ntohs(v6->sin6_port);
    }
    if (port != 53)
        return 0;
    return ksz_route_dns_response(message, length);
}

static int
worker_index(unsigned short port)
{
    if (port == 18101) return 0;
    if (port == 18102) return 1;
    if (port == 18103) return 2;
    return -1;
}

void
ksz_route_mark_unavailable(unsigned short port)
{
    int index = worker_index(port);
    if (index < 0) return;
    pthread_mutex_lock(&dns_mutex);
    worker_unavailable_until[index] = time(NULL) + KSZ_WORKER_COOLDOWN_SECONDS;
    pthread_mutex_unlock(&dns_mutex);
}

void
ksz_route_mark_available(unsigned short port)
{
    int index = worker_index(port);
    if (index < 0) return;
    pthread_mutex_lock(&dns_mutex);
    worker_unavailable_until[index] = 0;
    pthread_mutex_unlock(&dns_mutex);
}

void
ksz_route_set_worker_available (unsigned short port, int available)
{
    int index = worker_index (port);
    if (index < 0)
        return;
    pthread_mutex_lock (&dns_mutex);
    worker_forced_unavailable[index] = !available;
    if (available)
        worker_unavailable_until[index] = 0;
    pthread_mutex_unlock (&dns_mutex);
}

static KszService
lookup_address(int family, const unsigned char *address, int *found)
{
    size_t i;
    KszService result = KSZ_SERVICE_UNKNOWN;
    time_t now = time(NULL);

    if (found)
        *found = 0;
    pthread_mutex_lock(&dns_mutex);
    for (i = 0; i < KSZ_DNS_CACHE_CAPACITY; i++) {
        KszDnsEntry *entry = &dns_entries[i];
        if (entry->expires_at <= now) {
            if (entry->expires_at)
                memset(entry, 0, sizeof(*entry));
            continue;
        }
        if (entry->family == family &&
            memcmp(entry->address, address, family == AF_INET ? 4 : 16) == 0) {
            result = entry->service;
            if (found)
                *found = 1;
            break;
        }
    }
    pthread_mutex_unlock(&dns_mutex);
    return result;
}

static int
is_known_telegram_dc_ipv4(const unsigned char *address)
{
    static const unsigned char dc_ips[][4] = {
        {149, 154, 175, 50},
        {149, 154, 167, 51},
        {149, 154, 175, 100},
        {149, 154, 167, 91},
        {149, 154, 171, 5},
        {91, 105, 192, 100}
    };
    size_t i;
    for (i = 0; i < sizeof(dc_ips) / sizeof(dc_ips[0]); i++)
        if (memcmp(address, dc_ips[i], 4) == 0)
            return 1;
    return 0;
}

unsigned short
ksz_route_port_for_sockaddr(const struct sockaddr *address)
{
    KszService service;
    int found = 0;
    unsigned short destination_port = 0;
    const unsigned char *ipv4 = NULL;

    if (!address)
        return 0;
    if (address->sa_family == AF_INET) {
        const struct sockaddr_in *v4 = (const struct sockaddr_in *)address;
        destination_port = ntohs(v4->sin_port);
        ipv4 = (const unsigned char *)&v4->sin_addr;
        service = lookup_address(AF_INET, ipv4, &found);
    } else if (address->sa_family == AF_INET6) {
        const struct sockaddr_in6 *v6 = (const struct sockaddr_in6 *)address;
        destination_port = ntohs(v6->sin6_port);
        if (IN6_IS_ADDR_V4MAPPED(&v6->sin6_addr)) {
            ipv4 = ((const unsigned char *)&v6->sin6_addr) + 12;
            service = lookup_address(AF_INET, ipv4, &found);
        } else {
            service = lookup_address(AF_INET6,
                                     (const unsigned char *)&v6->sin6_addr,
                                     &found);
        }
    } else {
        return 0;
    }

    /* Exact Telegram DC IPv4 allowlist for clients that use literal DC IPs.
     * A DNS cache entry (including UNKNOWN/AMBIGUOUS) always takes precedence. */
    if (!found && destination_port == 443 && ipv4 &&
        is_known_telegram_dc_ipv4(ipv4))
        service = KSZ_SERVICE_TELEGRAM;

    {
        unsigned short port;
        int index;
        switch (service) {
        case KSZ_SERVICE_YOUTUBE: port = 18101; break;
        case KSZ_SERVICE_DISCORD: port = 18102; break;
        case KSZ_SERVICE_TELEGRAM: port = 18103; break;
        default: return 0;
        }
        index = worker_index(port);
        if (index >= 0) {
            int unavailable;
            pthread_mutex_lock(&dns_mutex);
            unavailable = worker_forced_unavailable[index] ||
                          worker_unavailable_until[index] > time(NULL);
            pthread_mutex_unlock(&dns_mutex);
            if (unavailable) return 0;
        }
        return port;
    }
}

void
ksz_route_clear_dns(void)
{
    pthread_mutex_lock(&dns_mutex);
    memset(dns_entries, 0, sizeof(dns_entries));
    pthread_mutex_unlock(&dns_mutex);
}

void
ksz_route_clear(void)
{
    pthread_mutex_lock(&dns_mutex);
    memset(dns_entries, 0, sizeof(dns_entries));
    memset(worker_unavailable_until, 0, sizeof(worker_unavailable_until));
    pthread_mutex_unlock(&dns_mutex);
}
