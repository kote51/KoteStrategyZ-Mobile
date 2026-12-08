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
route_v4(const unsigned char ip[4])
{
    struct sockaddr_in address;
    memset(&address, 0, sizeof(address));
    address.sin_family = AF_INET;
    memcpy(&address.sin_addr, ip, 4);
    return ksz_route_port_for_sockaddr((const struct sockaddr *)&address);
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

    length = dns_a_reply(reply, "cdn.discordapp.net", ip);
    assert(ksz_route_dns_response(reply, length) == 1);
    assert(route_v4(ip) == 0); /* shared IP must never cross-route */
}

static void
test_unknown_and_suffix_boundary(void)
{
    unsigned char reply[512];
    const unsigned char ip[4] = { 203, 0, 113, 10 };
    size_t length;

    ksz_route_clear();
    length = dns_a_reply(reply, "youtube.com.attacker.invalid", ip);
    assert(ksz_route_dns_response(reply, length) == 0);
    assert(route_v4(ip) == 0);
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

int
main(void)
{
    test_service_mapping_and_conflict();
    test_unknown_and_suffix_boundary();
    test_ipv6_and_dns_source_port();
    puts("KSZ native route tests passed");
    return 0;
}
