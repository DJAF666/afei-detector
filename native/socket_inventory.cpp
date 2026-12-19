#include <jni.h>
#include <netinet/in.h>
#include <sys/socket.h>

// 只分类已有的本进程套接字，不打开连接，不读取对端、数据或认证信息。
extern "C" JNIEXPORT jint JNICALL
Java_local_maple_monitor_LocalFiles_socketKind(JNIEnv*, jclass, jint fd) {
    int domain = 0;
    socklen_t size = sizeof(domain);
    if (getsockopt(fd, SOL_SOCKET, SO_DOMAIN, &domain, &size) != 0) return -1;
    if (domain == AF_UNIX) return 2;
    if (domain != AF_INET && domain != AF_INET6) return 0;
    int protocol = 0;
    size = sizeof(protocol);
    if (getsockopt(fd, SOL_SOCKET, SO_PROTOCOL, &protocol, &size) != 0) return -1;
    return protocol == IPPROTO_TCP ? 1 : 0;
}
