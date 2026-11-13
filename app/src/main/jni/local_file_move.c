#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <sys/syscall.h>
#include <unistd.h>

#define RENAME_NOREPLACE_FLAG 1u

JNIEXPORT jint JNICALL
Java_com_animeshelf_app_LocalFileMove_renameNoReplace(JNIEnv *env, jclass type,
                                                      jbyteArray source, jbyteArray target) {
    (void) type;
    jbyte *from = (*env)->GetByteArrayElements(env, source, NULL);
    if (from == NULL) return ENOMEM;
    jbyte *to = (*env)->GetByteArrayElements(env, target, NULL);
    if (to == NULL) {
        (*env)->ReleaseByteArrayElements(env, source, from, JNI_ABORT);
        return ENOMEM;
    }
    int result = syscall(__NR_renameat2, AT_FDCWD, from, AT_FDCWD, to, RENAME_NOREPLACE_FLAG);
    int error = result == 0 ? 0 : errno;
    (*env)->ReleaseByteArrayElements(env, target, to, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, source, from, JNI_ABORT);
    return error;
}
