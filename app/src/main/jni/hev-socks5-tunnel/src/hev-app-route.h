/*
 * Optional per-connection app classifier hook for the Android VPN.
 *
 * hev-socks5-tunnel itself has no Android dependencies. The JNI bridge
 * registers a callback that maps a 5-tuple from the TUN packet to the
 * Android UID/package selected in the WARP apps list.
 */

#ifndef __HEV_APP_ROUTE_H__
#define __HEV_APP_ROUTE_H__

#ifdef __cplusplus
extern "C" {
#endif

typedef int (*HevAppRouteClassifier) (int protocol, unsigned int local_ip,
                                      unsigned short local_port,
                                      unsigned int remote_ip,
                                      unsigned short remote_port);

void hev_app_route_set_classifier (HevAppRouteClassifier classifier);
int hev_app_route_is_warp (int protocol, unsigned int local_ip,
                           unsigned short local_port, unsigned int remote_ip,
                           unsigned short remote_port);

#ifdef __cplusplus
}
#endif

#endif /* __HEV_APP_ROUTE_H__ */
