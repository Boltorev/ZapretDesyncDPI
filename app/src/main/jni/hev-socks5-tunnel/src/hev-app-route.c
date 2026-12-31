/*
 * Per-connection app classifier hook for the Android VPN.
 */

#include "hev-app-route.h"

static HevAppRouteClassifier classifier;

void
hev_app_route_set_classifier (HevAppRouteClassifier value)
{
    classifier = value;
}

int
hev_app_route_is_warp (int protocol, unsigned int local_ip,
                       unsigned short local_port, unsigned int remote_ip,
                       unsigned short remote_port)
{
    if (!classifier)
        return 0;
    return classifier (protocol, local_ip, local_port, remote_ip, remote_port);
}
