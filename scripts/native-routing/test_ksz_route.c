#include "ksz-route.h"

#include <arpa/inet.h>
#include <assert.h>
#include <stdio.h>
#include <string.h>

static size_t
put_name(unsigned char *out, const char *name)
{
    size_t used = 0;
    const char *label = name;
    const char *dot;

    while ((dot = strchr(label, '.')) != NULL) {
        size_t length = (size_t)(dot - label);
        assert(length > 0 && length <= 63);
        out[used++] = (unsigned char)length;
        memcpy(out + used, label, length);
        used += length;
        label = dot + 1;
    }
    if (*label) {
        size_t length = strlen(label);
        assert(length <= 63);
        out[used++] = (unsigned char)length;
        memcpy(out + used, label, length);
        used += length;
    }
    out[used++] = 0;
    return used;
}

static size_t
dns_a_reply(unsigned char *out, const char *host, const unsigned char ip[4])
{
    size_t n = 0;
    memset(out, 0, 512);
    out[0] = 0x12; out[1] = 0x34;
    out[2] = 0x81; out[3] = 0x80;
    out[5] = 1; /* one question */
    out[7] = 1; /* one answer */
    n = 12;
    n += put_name(out + n, host);
    out[n++] = 0; out[n++] = 1; /* A */
    out[n++] = 0; out[n++] = 1; /* IN */
    out[n++] = 0xc0; out[n++] = 0x0c; /* owner -> question */
    out[n++] = 0; out[n++] = 1; /* A */
    out[n++] = 0; out[n++] = 1; /* IN */
    out[n++] = 0; out[n++] = 0; out[n++] = 0; out[n++] = 60;
    out[n++] = 0; out[n++] = 4;
    memcpy(out + n, ip, 4);
    return n + 4;
}

static size_t
dns_cname_reply(unsigned char *out, const unsigned char ip[4],
                const unsigned char unrelated_ip[4])
{
    size_t n = 12;
    size_t target_offset;
    memset(out, 0, 512);
    out[0] = 0x12; out[1] = 0x36;
    out[2] = 0x81; out[3] = 0x80;
    out[5] = 1;
    out[7] = 3;
    n += put_name(out + n, "www.youtube.com");
    out[n++] = 0; out[n++] = 1;
    out[n++] = 0; out[n++] = 1;

    out[n++] = 0xc0; out[n++] = 0x0c;
    out[n++] = 0; out[n++] = 5; /* CNAME */
    out[n++] = 0; out[n++] = 1;
    out[n++] = 0; out[n++] = 0; out[n++] = 0; out[n++] = 60;
    target_offset = n + 2;
    {
        unsigned char name[256];
        size_t name_len = put_name(name, "r1.googlevideo.com");
        out[n++] = (unsigned char)(name_len >> 8);
        out[n++] = (unsigned char)name_len;
        memcpy(out + n, name, name_len);
        n += name_len;
    }

    out[n++] = (unsigned char)(0xc0 | ((target_offset >> 8) & 0x3f));
    out[n++] = (unsigned char)(target_offset & 0xff);
    out[n++] = 0; out[n++] = 1;
    out[n++] = 0; out[n++] = 1;
    out[n++] = 0; out[n++] = 0; out[n++] = 0; out[n++] = 60;
    out[n++] = 0; out[n++] = 4;
    memcpy(out + n, ip, 4); n += 4;

    n += put_name(out + n, "unrelated.invalid");
    out[n++] = 0; out[n++] = 1;
    out[n++] = 0; out[n++] = 1;
    out[n++] = 0; out[n++] = 0; out[n++] = 0; out[n++] = 60;
    out[n++] = 0; out[n++] = 4;
    memcpy(out + n, unrelated_ip, 4); n += 4;
    return n;
}

static size_t
dns_aaaa_reply(unsigned char *out, const char *host, const unsigned char ip[16])
{
    size_t n = 0;
    memset(out, 0, 512);
    out[0] = 0x12; out[1] = 0x35;
    out[2] = 0x81; out[3] = 0x80;
    out[5] = 1;
    out[7] = 1;
    n = 12;
    n += put_name(out + n, host);
    out[n++] = 0; out[n++] = 28; /* AAAA */
    out[n++] = 0; out[n++] = 1;
    out[n++] = 0xc0; out[n++] = 0x0c;
    out[n++] = 0; out[n++] = 28;
    out[n++] = 0; out[n++] = 1;
    out[n++] = 0; out[n++] = 0; out[n++] = 0; out[n++] = 60;
    out[n++] = 0; out[n++] = 16;
    memcpy(out + n, ip, 16);
    return n + 16;
}

static unsigned short
route_v4_port(const unsigned char ip[4], unsigned short port)
{
    struct sockaddr_in address;
    memset(&address, 0, sizeof(address));
    address.sin_family = AF_INET;
    address.sin_port = htons(port);
    memcpy(&address.sin_addr, ip, 4);
    return ksz_route_port_for_sockaddr((const struct sockaddr *)&address);
}

static unsigned short
route_v4(const unsigned char ip[4])
{
    return route_v4_port(ip, 443);
}

static void
test_service_mapping_and_conflict(void)
{
    unsigned char reply[512];
    const unsigned char ip[4] = { 203, 0, 113, 9 };
    size_t length = dns_a_reply(reply, "r1---sn.googlevideo.com", ip);

    ksz_route_clear();
    assert(ksz_route_dns_response(reply, length) == 1);
    assert(route_v4(ip) == 18101);
    ksz_route_mark_unavailable(18101);
    assert(route_v4(ip) == 0);
    ksz_route_mark_available(18101);
    assert(route_v4(ip) == 18101);
    ksz_route_set_worker_available(18101, 0);
    assert(route_v4(ip) == 0);
    ksz_route_clear_dns();
    length = dns_a_reply(reply, "r1---sn.googlevideo.com", ip);
    assert(ksz_route_dns_response(reply, length) == 1);
    assert(route_v4(ip) == 0); /* network handover cache clear must not revive a dead worker */
    ksz_route_clear(); /* TUN restart must preserve an explicitly dead worker */
    length = dns_a_reply(reply, "r1---sn.googlevideo.com", ip);
    assert(ksz_route_dns_response(reply, length) == 1);
    assert(route_v4(ip) == 0);
    ksz_route_set_worker_available(18101, 1);
    assert(route_v4(ip) == 18101);

    length = dns_a_reply(reply, "unrelated.invalid", ip);
    assert(ksz_route_dns_response(reply, length) == 1);
    assert(route_v4(ip) == 0);

    length = dns_a_reply(reply, "cdn.discordapp.net", ip);
    assert(ksz_route_dns_response(reply, length) == 1);
    assert(route_v4(ip) == 0); /* shared IP must never cross-route */
}

static void
test_cname_chain_and_unrelated_answer(void)
{
    unsigned char reply[512];
    const unsigned char ip[4] = { 203, 0, 113, 11 };
    const unsigned char unrelated[4] = { 203, 0, 113, 12 };
    size_t length = dns_cname_reply(reply, ip, unrelated);

    ksz_route_clear();
    assert(ksz_route_dns_response(reply, length) == 1);
    assert(route_v4(ip) == 18101);
    assert(route_v4(unrelated) == 0);
}

static void
test_udp_and_quic_destination_classification(void)
{
    unsigned char reply[512];
    const unsigned char discord_ip[4] = { 203, 0, 113, 77 };
    size_t length = dns_a_reply(reply, "discord.com", discord_ip);

    ksz_route_clear();
    assert(ksz_route_dns_response(reply, length) == 1);
    /* The address classifier is transport-agnostic. The generated UDP session intentionally keeps the shared route until a UDP worker relay exists. */
    assert(route_v4_port(discord_ip, 443) == 18102);
    assert(route_v4_port(discord_ip, 3478) == 18102);
    /* Unknown UDP destinations remain on the shared safe-default route. */
    {
        const unsigned char unknown_ip[4] = { 203, 0, 113, 78 };
        assert(route_v4_port(unknown_ip, 443) == 0);
    }
}

static void
test_static_telegram_dc_ports(void)
{
    const unsigned char dc1[4] = { 149, 154, 175, 50 };
    ksz_route_clear();
    assert(route_v4_port(dc1, 443) == 18103);
    assert(route_v4_port(dc1, 80) == 18103);
    assert(route_v4_port(dc1, 5222) == 18103);
}

static void
test_unknown_and_suffix_boundary(void)
{
    unsigned char reply[512];
    const unsigned char ip[4] = { 203, 0, 113, 10 };
    size_t length;

    ksz_route_clear();
    length = dns_a_reply(reply, "youtube.com.attacker.invalid", ip);
    assert(ksz_route_dns_response(reply, length) == 1);
    assert(route_v4(ip) == 0);
    length = dns_a_reply(reply, "www.youtube.com", ip);
    assert(ksz_route_dns_response(reply, length) == 1);
    assert(route_v4(ip) == 0);
}

static void
test_telegram_dc_literal_allowlist(void)
{
    unsigned char reply[512];
    static const unsigned char dc_ips[][4] = {
        {149, 154, 175, 50},
        {149, 154, 167, 51},
        {149, 154, 175, 100},
        {149, 154, 167, 91},
        {149, 154, 171, 5},
        {91, 105, 192, 100}
    };
    size_t i;

    ksz_route_clear();
    for (i = 0; i < sizeof(dc_ips) / sizeof(dc_ips[0]); i++)
        assert(route_v4(dc_ips[i]) == 18103);
    assert(route_v4_port(dc_ips[0], 80) == 18103);

    /* An explicit unknown DNS answer overrides the static allowlist. */
    {
        size_t length = dns_a_reply(reply, "unrelated.invalid", dc_ips[0]);
        assert(ksz_route_dns_response(reply, length) == 1);
    }
    assert(route_v4(dc_ips[0]) == 0);
}

static void
test_ipv6_and_dns_source_port(void)
{
    unsigned char reply[512];
    const unsigned char ip[16] = {
        0x20, 0x01, 0x0d, 0xb8, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 1
    };
    struct sockaddr_in6 address6;
    struct sockaddr_in source4;
    size_t length;

    ksz_route_clear();
    length = dns_aaaa_reply(reply, "api.telegram.org", ip);
    memset(&source4, 0, sizeof(source4));
    source4.sin_family = AF_INET;
    source4.sin_port = htons(443);
    assert(ksz_route_dns_response_from((const struct sockaddr *)&source4,
                                       reply, length) == 0);
    source4.sin_port = htons(53);
    assert(ksz_route_dns_response_from((const struct sockaddr *)&source4,
                                       reply, length) == 1);

    memset(&address6, 0, sizeof(address6));
    address6.sin6_family = AF_INET6;
    memcpy(&address6.sin6_addr, ip, 16);
    assert(ksz_route_port_for_sockaddr((const struct sockaddr *)&address6) == 18103);
}

static void
test_ai_and_social_service_routes(void)
{
    unsigned char reply[512];
    const unsigned char ip[4] = { 203, 0, 113, 44 };
    struct { const char *host; unsigned short port; } cases[] = {
        { "chatgpt.com", 18112 }, { "gemini.google.com", 18113 },
        { "claude.ai", 18114 }, { "www.perplexity.ai", 18115 },
        { "grok.com", 18116 }, { "chat.deepseek.com", 18117 },
        { "www.threads.net", 18118 }, { "www.linkedin.com", 18119 },
        { "www.reddit.com", 18120 }, { "www.snapchat.com", 18121 },
        { "www.pinterest.com", 18122 }, { "signal.org", 18123 },
        { "www.viber.com", 18124 }, { "vimeo.com", 18125 }
    };
    size_t i;
    for (i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        size_t length;
        ksz_route_clear();
        ksz_route_set_worker_available(cases[i].port, 1);
        length = dns_a_reply(reply, cases[i].host, ip);
        assert(ksz_route_dns_response(reply, length) == 1);
        assert(route_v4(ip) == cases[i].port);
    }
}

int
main(void)
{
    test_service_mapping_and_conflict();
    test_cname_chain_and_unrelated_answer();
    test_static_telegram_dc_ports();
    test_udp_and_quic_destination_classification();
    test_unknown_and_suffix_boundary();
    test_telegram_dc_literal_allowlist();
    test_ipv6_and_dns_source_port();
    test_ai_and_social_service_routes();
    puts("KSZ native route tests passed");
    return 0;
}
