#define _GNU_SOURCE
#include <dlfcn.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <sys/socket.h>

// A game that presents and sends on the same thread stalls until the small
// socket buffer drains. A larger buffer lets that send return.

enum { GUEST_SOCKET_BUFFER = 512 * 1024 };

static int (*real_socket)(int, int, int);
static int (*real_accept)(int, struct sockaddr *, socklen_t *);
static int (*real_accept4)(int, struct sockaddr *, socklen_t *, int);
static int (*real_connect)(int, const struct sockaddr *, socklen_t);
static int (*real_setsockopt)(int, int, int, const void *, socklen_t);

static void resolve(void) {
    if (!real_socket) real_socket = dlsym(RTLD_NEXT, "socket");
    if (!real_accept) real_accept = dlsym(RTLD_NEXT, "accept");
    if (!real_accept4) real_accept4 = dlsym(RTLD_NEXT, "accept4");
    if (!real_connect) real_connect = dlsym(RTLD_NEXT, "connect");
    if (!real_setsockopt) real_setsockopt = dlsym(RTLD_NEXT, "setsockopt");
}

static int internet_socket(int fd) {
    int domain = 0;
    int type = 0;
    socklen_t len = sizeof(domain);
    if (!real_setsockopt) return 0;
    if (getsockopt(fd, SOL_SOCKET, SO_DOMAIN, &domain, &len) != 0) return 0;
    if (domain != AF_INET && domain != AF_INET6) return 0;
    len = sizeof(type);
    if (getsockopt(fd, SOL_SOCKET, SO_TYPE, &type, &len) != 0) return 0;
    return type == SOCK_STREAM || type == SOCK_DGRAM;
}

static void tune(int fd) {
    int buf = GUEST_SOCKET_BUFFER;
    int type = 0;
    socklen_t len = sizeof(type);
    if (!internet_socket(fd)) return;
    real_setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &buf, sizeof(buf));
    real_setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &buf, sizeof(buf));
    if (getsockopt(fd, SOL_SOCKET, SO_TYPE, &type, &len) == 0 && type == SOCK_STREAM) {
        int on = 1;
        real_setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &on, sizeof(on));
    }
}

int socket(int domain, int type, int protocol) {
    resolve();
    int fd = real_socket(domain, type, protocol);
    if (fd >= 0) tune(fd);
    return fd;
}

int accept(int fd, struct sockaddr *addr, socklen_t *len) {
    resolve();
    int accepted = real_accept(fd, addr, len);
    if (accepted >= 0) tune(accepted);
    return accepted;
}

int accept4(int fd, struct sockaddr *addr, socklen_t *len, int flags) {
    resolve();
    int accepted = real_accept4(fd, addr, len, flags);
    if (accepted >= 0) tune(accepted);
    return accepted;
}

int connect(int fd, const struct sockaddr *addr, socklen_t len) {
    resolve();
    int result = real_connect(fd, addr, len);
    if (fd >= 0) tune(fd);
    return result;
}

int setsockopt(int fd, int level, int name, const void *value, socklen_t len) {
    resolve();
    if (level == SOL_SOCKET && (name == SO_SNDBUF || name == SO_RCVBUF) &&
        value != 0 && len >= (socklen_t) sizeof(int) && internet_socket(fd)) {
        int requested = *(const int *) value;
        if (requested < GUEST_SOCKET_BUFFER) {
            int buf = GUEST_SOCKET_BUFFER;
            return real_setsockopt(fd, level, name, &buf, sizeof(buf));
        }
    }
    return real_setsockopt(fd, level, name, value, len);
}
