#ifndef DUALROUTE_JNI_BRIDGE_H
#define DUALROUTE_JNI_BRIDGE_H

#include <jni.h>
#include <stdint.h>

int dr_protect_fd(int fd);
int dr_resolve_owner_uid(int proto, const char *src_ip, int src_port, const char *dst_ip, int dst_port);
int dr_bind_sock_to_network(uint64_t net_handle, int fd);
void dr_log_info(const char *msg);
void dr_log_warn(const char *msg);

#endif
