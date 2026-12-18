#define _GNU_SOURCE
#include <jni.h>
#include <android/multinetwork.h>
#include <arpa/inet.h>
#include <errno.h>
#include <linux/errqueue.h>
#include <netinet/in.h>
#include <poll.h>
#include <stdint.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

#ifndef IP_RECVERR
#define IP_RECVERR 11
#endif
#ifndef IPV6_RECVERR
#define IPV6_RECVERR 25
#endif

static void throw_io(JNIEnv *env, const char *message) {
    jclass type = (*env)->FindClass(env, "java/io/IOException");
    if (type != NULL) (*env)->ThrowNew(env, type, message);
}

static int family_for_length(jsize length) {
    if (length == 4) return AF_INET;
    if (length == 16) return AF_INET6;
    return AF_UNSPEC;
}

static int socket_error_queue(int fd, int family) {
    int enabled = 1;
    if (family == AF_INET)
        return setsockopt(fd, IPPROTO_IP, IP_RECVERR, &enabled, sizeof(enabled));
    return setsockopt(fd, IPPROTO_IPV6, IPV6_RECVERR, &enabled, sizeof(enabled));
}

JNIEXPORT jint JNICALL
Java_com_voidlysmart_TraceNative_openSocket(JNIEnv *env, jclass clazz, jint address_length, jlong network_handle) {
    (void) clazz;
    int family = family_for_length(address_length);
    if (family == AF_UNSPEC) {
        throw_io(env, "Unsupported address family");
        return -1;
    }

    int fd = socket(family, SOCK_DGRAM | SOCK_CLOEXEC, IPPROTO_UDP);
    if (fd < 0) {
        throw_io(env, "Could not open traceroute UDP socket");
        return -1;
    }
    if (android_setsocknetwork((net_handle_t) (uint64_t) network_handle, fd) != 0 ||
        socket_error_queue(fd, family) != 0) {
        close(fd);
        throw_io(env, "Could not bind traceroute socket to the selected network");
        return -1;
    }

    if (family == AF_INET) {
        struct sockaddr_in local;
        memset(&local, 0, sizeof(local));
        local.sin_family = AF_INET;
        local.sin_addr.s_addr = htonl(INADDR_ANY);
        if (bind(fd, (struct sockaddr *) &local, sizeof(local)) != 0) {
            close(fd);
            throw_io(env, "Could not bind traceroute UDP socket");
            return -1;
        }
    } else {
        struct sockaddr_in6 local;
        memset(&local, 0, sizeof(local));
        local.sin6_family = AF_INET6;
        local.sin6_addr = in6addr_any;
        if (bind(fd, (struct sockaddr *) &local, sizeof(local)) != 0) {
            close(fd);
            throw_io(env, "Could not bind traceroute UDP socket");
            return -1;
        }
    }
    return fd;
}

JNIEXPORT void JNICALL
Java_com_voidlysmart_TraceNative_sendProbe(JNIEnv *env, jclass clazz, jint fd, jbyteArray address,
                                           jint scope_id, jint ttl, jint destination_port) {
    (void) clazz;
    jsize length = (*env)->GetArrayLength(env, address);
    int family = family_for_length(length);
    if (family == AF_UNSPEC || ttl < 1 || ttl > 30 || destination_port < 1 || destination_port > 65535) {
        throw_io(env, "Invalid traceroute probe");
        return;
    }

    uint8_t destination_bytes[16];
    (*env)->GetByteArrayRegion(env, address, 0, length, (jbyte *) destination_bytes);
    if ((*env)->ExceptionCheck(env)) return;

    int hop_limit = ttl;
    int option_result = family == AF_INET
        ? setsockopt(fd, IPPROTO_IP, IP_TTL, &hop_limit, sizeof(hop_limit))
        : setsockopt(fd, IPPROTO_IPV6, IPV6_UNICAST_HOPS, &hop_limit, sizeof(hop_limit));
    if (option_result != 0) {
        throw_io(env, "Could not set traceroute hop limit");
        return;
    }

    uint8_t payload[12] = { 'V', 'O', 'I', 'D', 'L', 'Y', 'T', 'R', 0, 0, 0, 0 };
    payload[8] = (uint8_t) ttl;
    payload[9] = (uint8_t) ((destination_port >> 8) & 0xff);
    payload[10] = (uint8_t) (destination_port & 0xff);
    payload[11] = 0xA5;

    ssize_t sent;
    if (family == AF_INET) {
        struct sockaddr_in destination;
        memset(&destination, 0, sizeof(destination));
        destination.sin_family = AF_INET;
        destination.sin_port = htons((uint16_t) destination_port);
        memcpy(&destination.sin_addr, destination_bytes, 4);
        sent = sendto(fd, payload, sizeof(payload), 0, (struct sockaddr *) &destination, sizeof(destination));
    } else {
        struct sockaddr_in6 destination;
        memset(&destination, 0, sizeof(destination));
        destination.sin6_family = AF_INET6;
        destination.sin6_port = htons((uint16_t) destination_port);
        destination.sin6_scope_id = (uint32_t) scope_id;
        memcpy(&destination.sin6_addr, destination_bytes, 16);
        sent = sendto(fd, payload, sizeof(payload), 0, (struct sockaddr *) &destination, sizeof(destination));
    }
    if (sent != (ssize_t) sizeof(payload)) throw_io(env, "Could not send traceroute probe");
}

static int address_matches(const struct sockaddr_storage *name, int family,
                           const uint8_t *target, uint16_t port) {
    if (family == AF_INET) {
        const struct sockaddr_in *value = (const struct sockaddr_in *) name;
        return value->sin_family == AF_INET && value->sin_port == htons(port) &&
            memcmp(&value->sin_addr, target, 4) == 0;
    }
    const struct sockaddr_in6 *value = (const struct sockaddr_in6 *) name;
    return value->sin6_family == AF_INET6 && value->sin6_port == htons(port) &&
        memcmp(&value->sin6_addr, target, 16) == 0;
}

static int64_t monotonic_millis(void) {
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return 0;
    return (int64_t) now.tv_sec * 1000 + now.tv_nsec / 1000000;
}

JNIEXPORT jbyteArray JNICALL
Java_com_voidlysmart_TraceNative_awaitReply(JNIEnv *env, jclass clazz, jint fd, jbyteArray address,
                                             jint destination_port, jint timeout_ms) {
    (void) clazz;
    jsize length = (*env)->GetArrayLength(env, address);
    int family = family_for_length(length);
    if (family == AF_UNSPEC || timeout_ms < 1 || timeout_ms > 100) {
        throw_io(env, "Invalid traceroute wait interval");
        return NULL;
    }

    uint8_t target[16];
    (*env)->GetByteArrayRegion(env, address, 0, length, (jbyte *) target);
    if ((*env)->ExceptionCheck(env)) return NULL;

    int64_t deadline = monotonic_millis() + timeout_ms;
    while (1) {
        int64_t remaining = deadline - monotonic_millis();
        if (remaining <= 0) return NULL;
        struct pollfd descriptor = { .fd = fd, .events = POLLERR | POLLIN, .revents = 0 };
        int ready = poll(&descriptor, 1, (int) remaining);
        if (ready == 0) return NULL;
        if (ready < 0) {
            if (errno == EINTR) continue;
            throw_io(env, "Traceroute wait failed");
            return NULL;
        }
        if ((descriptor.revents & (POLLERR | POLLIN)) == 0) continue;

        uint8_t data[64];
        uint8_t control[512];
        struct sockaddr_storage original;
        memset(&original, 0, sizeof(original));
        struct iovec vector = { .iov_base = data, .iov_len = sizeof(data) };
        struct msghdr message;
        memset(&message, 0, sizeof(message));
        message.msg_name = &original;
        message.msg_namelen = sizeof(original);
        message.msg_iov = &vector;
        message.msg_iovlen = 1;
        message.msg_control = control;
        message.msg_controllen = sizeof(control);
        ssize_t received = recvmsg(fd, &message, MSG_ERRQUEUE | MSG_DONTWAIT);
        if (received < 0) {
            if (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR) continue;
            throw_io(env, "Could not read traceroute error queue");
            return NULL;
        }
        if ((message.msg_flags & MSG_CTRUNC) != 0 ||
            !address_matches(&original, family, target, (uint16_t) destination_port)) continue;

        struct sock_extended_err *extended = NULL;
        for (struct cmsghdr *header = CMSG_FIRSTHDR(&message); header != NULL;
             header = CMSG_NXTHDR(&message, header)) {
            int expected_level = family == AF_INET ? IPPROTO_IP : IPPROTO_IPV6;
            int expected_type = family == AF_INET ? IP_RECVERR : IPV6_RECVERR;
            if (header->cmsg_level == expected_level && header->cmsg_type == expected_type &&
                header->cmsg_len >= CMSG_LEN(sizeof(struct sock_extended_err))) {
                extended = (struct sock_extended_err *) CMSG_DATA(header);
                break;
            }
        }
        if (extended == NULL) continue;

        struct sockaddr *offender = SO_EE_OFFENDER(extended);
        int expected_origin = family == AF_INET ? SO_EE_ORIGIN_ICMP : SO_EE_ORIGIN_ICMP6;
        if (extended->ee_origin != expected_origin || offender == NULL || offender->sa_family != family) continue;

        const uint8_t *source_bytes;
        /* Kotlin header: kind (0 TTL-exceeded, 1 destination, 2 terminal ICMP), address length, bytes. */
        uint8_t response[18];
        response[0] = 0;
        response[1] = family == AF_INET ? 4 : 16;
        if (family == AF_INET) {
            const struct sockaddr_in *source = (const struct sockaddr_in *) offender;
            source_bytes = (const uint8_t *) &source->sin_addr;
            memcpy(response + 2, source_bytes, 4);
            if (extended->ee_type == 3 && extended->ee_code == 3 && memcmp(source_bytes, target, 4) == 0)
                response[0] = 1;
            else if (!(extended->ee_type == 11 && extended->ee_code == 0))
                response[0] = 2;
            jbyteArray result = (*env)->NewByteArray(env, 6);
            if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, 6, (const jbyte *) response);
            return result;
        }

        const struct sockaddr_in6 *source = (const struct sockaddr_in6 *) offender;
        source_bytes = (const uint8_t *) &source->sin6_addr;
        memcpy(response + 2, source_bytes, 16);
        if (extended->ee_type == 1 && extended->ee_code == 4 && memcmp(source_bytes, target, 16) == 0)
            response[0] = 1;
        else if (!(extended->ee_type == 3 && extended->ee_code == 0))
            response[0] = 2;
        jbyteArray result = (*env)->NewByteArray(env, 18);
        if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, 18, (const jbyte *) response);
        return result;
    }
}

JNIEXPORT void JNICALL
Java_com_voidlysmart_TraceNative_closeSocket(JNIEnv *env, jclass clazz, jint fd) {
    (void) env;
    (void) clazz;
    if (fd >= 0) close(fd);
}
