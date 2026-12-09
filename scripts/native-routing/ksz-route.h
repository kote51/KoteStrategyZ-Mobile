#ifndef KSZ_ROUTE_H
#define KSZ_ROUTE_H

#include <stddef.h>
#include <sys/socket.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Returns the number of classified A/AAAA records learned from a DNS reply. */
int ksz_route_dns_response(const unsigned char *message, size_t length);
int ksz_route_dns_response_from(const struct sockaddr *source,
                                const unsigned char *message, size_t length);

/* Returns a service worker SOCKS port, or zero to use the shared safe default. */
unsigned short ksz_route_port_for_sockaddr(const struct sockaddr *address);
int ksz_route_is_worker_port(unsigned short port);
void ksz_route_mark_unavailable(unsigned short port);
void ksz_route_mark_available(unsigned short port);
void ksz_route_set_worker_available(unsigned short port, int available);

/* Clears all DNS-derived routes (e.g. before a new VPN network generation). */
void ksz_route_clear_dns(void);
void ksz_route_clear(void);

#ifdef __cplusplus
}
#endif

#endif
