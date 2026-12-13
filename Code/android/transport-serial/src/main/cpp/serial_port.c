/*
 * 安卓原生串口（/dev/ttyS*）访问：termios 配置 + select 超时读。
 * 对应 Kotlin 侧 com.duelspot.stepper.transport.serial.NativeSerialPort。
 */
#include <jni.h>
#include <fcntl.h>
#include <unistd.h>
#include <termios.h>
#include <sys/select.h>
#include <sys/ioctl.h>
#include <linux/serial.h>
#include <errno.h>
#include <string.h>

/**
 * 设置 RS485 模式：
 *   -1 = 自动（先 RTS_ON_SEND，再仅 ENABLED）
 *    0 = 不启用（普通串口）
 *    1 = ENABLED（方向由驱动自动控制）
 *    2 = ENABLED | RTS_ON_SEND（发送时拉 RTS）
 * 返回 0 成功，-1 表示内核不支持。
 */
static int set_rs485_mode(int fd, int mode) {
    struct serial_rs485 rs485;

    if (mode == 0) {
        memset(&rs485, 0, sizeof(rs485));
        return ioctl(fd, TIOCSRS485, &rs485) == 0 ? 0 : -1;
    }

    memset(&rs485, 0, sizeof(rs485));
    if (mode == 2) {
        rs485.flags = SER_RS485_ENABLED | SER_RS485_RTS_ON_SEND;
        return ioctl(fd, TIOCSRS485, &rs485) == 0 ? 0 : -1;
    }
    if (mode == 1) {
        rs485.flags = SER_RS485_ENABLED;
        return ioctl(fd, TIOCSRS485, &rs485) == 0 ? 0 : -1;
    }

    /* 自动模式 */
    rs485.flags = SER_RS485_ENABLED | SER_RS485_RTS_ON_SEND;
    if (ioctl(fd, TIOCSRS485, &rs485) == 0) return 0;
    memset(&rs485, 0, sizeof(rs485));
    rs485.flags = SER_RS485_ENABLED;
    return ioctl(fd, TIOCSRS485, &rs485) == 0 ? 0 : -1;
}

static speed_t baud_to_speed(jint baudrate) {
    switch (baudrate) {
        case 1200: return B1200;
        case 2400: return B2400;
        case 4800: return B4800;
        case 9600: return B9600;
        case 19200: return B19200;
        case 38400: return B38400;
        case 57600: return B57600;
        case 115200: return B115200;
        case 230400: return B230400;
        default: return B115200;
    }
}

static int get_fd(JNIEnv *env, jobject fileDescriptor) {
    jclass cls = (*env)->GetObjectClass(env, fileDescriptor);
    jfieldID field = (*env)->GetFieldID(env, cls, "descriptor", "I");
    if (field == NULL) return -1;
    return (*env)->GetIntField(env, fileDescriptor, field);
}

JNIEXPORT jobject JNICALL
Java_com_duelspot_stepper_transport_serial_NativeSerialPort_open(
        JNIEnv *env, jclass clazz, jstring path, jint baudrate,
        jint dataBits, jint parity, jint stopBits, jint rs485Mode) {
    const char *path_utf = (*env)->GetStringUTFChars(env, path, NULL);
    int fd = open(path_utf, O_RDWR | O_NOCTTY | O_NONBLOCK);
    (*env)->ReleaseStringUTFChars(env, path, path_utf);
    if (fd == -1) return NULL;

    struct termios cfg;
    if (tcgetattr(fd, &cfg) != 0) {
        close(fd);
        return NULL;
    }

    cfmakeraw(&cfg);
    speed_t speed = baud_to_speed(baudrate);
    cfsetispeed(&cfg, speed);
    cfsetospeed(&cfg, speed);

    cfg.c_cflag &= ~CSIZE;
    if (dataBits == 7) cfg.c_cflag |= CS7;
    else if (dataBits == 6) cfg.c_cflag |= CS6;
    else cfg.c_cflag |= CS8;

    if (stopBits == 2) cfg.c_cflag |= CSTOPB;
    else cfg.c_cflag &= ~CSTOPB;

    switch (parity) {
        case 1: /* even */
            cfg.c_cflag |= PARENB;
            cfg.c_cflag &= ~PARODD;
            cfg.c_iflag |= INPCK;
            break;
        case 2: /* odd */
            cfg.c_cflag |= (PARENB | PARODD);
            cfg.c_iflag |= INPCK;
            break;
        default: /* none */
            cfg.c_cflag &= ~PARENB;
            cfg.c_iflag &= ~INPCK;
            break;
    }

    cfg.c_cflag |= (CLOCAL | CREAD);
    cfg.c_cflag &= ~CRTSCTS;
    cfg.c_cc[VMIN] = 0;
    cfg.c_cc[VTIME] = 0;

    if (tcsetattr(fd, TCSANOW, &cfg) != 0) {
        close(fd);
        return NULL;
    }
    set_rs485_mode(fd, rs485Mode);
    tcflush(fd, TCIOFLUSH);

    jclass fdClass = (*env)->FindClass(env, "java/io/FileDescriptor");
    if (fdClass == NULL) {
        close(fd);
        return NULL;
    }
    jmethodID constructor = (*env)->GetMethodID(env, fdClass, "<init>", "()V");
    jfieldID descriptorField = (*env)->GetFieldID(env, fdClass, "descriptor", "I");
    if (constructor == NULL || descriptorField == NULL) {
        close(fd);
        return NULL;
    }
    jobject fileDescriptor = (*env)->NewObject(env, fdClass, constructor);
    (*env)->SetIntField(env, fileDescriptor, descriptorField, fd);
    return fileDescriptor;
}

/** 返回读到字节数；0 = 超时无数据；-1 = 出错 */
JNIEXPORT jint JNICALL
Java_com_duelspot_stepper_transport_serial_NativeSerialPort_read(
        JNIEnv *env, jclass clazz, jobject fileDescriptor, jbyteArray buffer, jint timeoutMs) {
    int fd = get_fd(env, fileDescriptor);
    if (fd < 0) return -1;

    fd_set readFds;
    FD_ZERO(&readFds);
    FD_SET(fd, &readFds);
    struct timeval tv;
    tv.tv_sec = timeoutMs / 1000;
    tv.tv_usec = (timeoutMs % 1000) * 1000;

    int ready = select(fd + 1, &readFds, NULL, NULL, &tv);
    if (ready < 0) {
        if (errno == EINTR) return 0;
        return -1;
    }
    if (ready == 0) return 0;

    jsize capacity = (*env)->GetArrayLength(env, buffer);
    jbyte *data = (*env)->GetByteArrayElements(env, buffer, NULL);
    if (data == NULL) return -1;
    ssize_t count = read(fd, (void *) data, (size_t) capacity);
    (*env)->ReleaseByteArrayElements(env, buffer, data, 0);

    if (count < 0) {
        if (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR) return 0;
        return -1;
    }
    return (jint) count;
}

/** 返回写入字节数；<0 表示出错 */
JNIEXPORT jint JNICALL
Java_com_duelspot_stepper_transport_serial_NativeSerialPort_write(
        JNIEnv *env, jclass clazz, jobject fileDescriptor, jbyteArray buffer, jint length) {
    int fd = get_fd(env, fileDescriptor);
    if (fd < 0) return -1;

    jbyte *data = (*env)->GetByteArrayElements(env, buffer, NULL);
    if (data == NULL) return -1;
    ssize_t count = write(fd, (void *) data, (size_t) length);
    (*env)->ReleaseByteArrayElements(env, buffer, data, JNI_ABORT);
    if (count < 0) return -1;
    tcdrain(fd);
    return (jint) count;
}

/** 查询当前 RS485 配置：返回 flags，-1 表示内核不支持 */
/** 手动控制 RTS（有的板子用 RTS 做 485 方向脚，内核不支持 TIOCSRS485 时的兜底） */
JNIEXPORT jint JNICALL
Java_com_duelspot_stepper_transport_serial_NativeSerialPort_setRts(
        JNIEnv *env, jclass clazz, jobject fileDescriptor, jint on) {
    int fd = get_fd(env, fileDescriptor);
    if (fd < 0) return -1;
    int flag = TIOCM_RTS;
    int request = on ? TIOCMBIS : TIOCMBIC;
    return ioctl(fd, request, &flag) == 0 ? 0 : -1;
}
JNIEXPORT jint JNICALL
Java_com_duelspot_stepper_transport_serial_NativeSerialPort_queryRs485(
        JNIEnv *env, jclass clazz, jobject fileDescriptor) {
    int fd = get_fd(env, fileDescriptor);
    if (fd < 0) return -1;
    struct serial_rs485 rs485;
    memset(&rs485, 0, sizeof(rs485));
    if (ioctl(fd, TIOCGRS485, &rs485) != 0) return -1;
    return (jint) rs485.flags;
}

JNIEXPORT void JNICALL
Java_com_duelspot_stepper_transport_serial_NativeSerialPort_close(
        JNIEnv *env, jclass clazz, jobject fileDescriptor) {
    int fd = get_fd(env, fileDescriptor);
    if (fd >= 0) close(fd);
}
