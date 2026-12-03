#include <jni.h>

#include <EGL/egl.h>
#include <GLES3/gl31.h>
#include <GLES2/gl2ext.h>
#include <pthread.h>

// The GLES Java API exposes only the 32-bit query result. Use the extension for
// both recording and reading timestamps without clipping the hardware counter.
static pthread_once_t resolve_once = PTHREAD_ONCE_INIT;
static PFNGLQUERYCOUNTEREXTPROC query_counter;
static PFNGLGETQUERYOBJECTUI64VEXTPROC get_query_object_ui64;

static void resolve_queries(void) {
    query_counter = (PFNGLQUERYCOUNTEREXTPROC)eglGetProcAddress("glQueryCounterEXT");
    get_query_object_ui64 = (PFNGLGETQUERYOBJECTUI64VEXTPROC)
            eglGetProcAddress("glGetQueryObjectui64vEXT");
}

JNIEXPORT jboolean JNICALL
Java_com_limelight_sbs_ClientSbsGpuTimer_nativeHasTimestampQueries(JNIEnv* env, jclass type) {
    (void)env;
    (void)type;
    pthread_once(&resolve_once, resolve_queries);
    return query_counter && get_query_object_ui64 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_limelight_sbs_ClientSbsGpuTimer_nativeQueryTimestamp(JNIEnv* env, jclass type, jint id) {
    (void)env;
    (void)type;
    query_counter((GLuint)id, GL_TIMESTAMP_EXT);
}

JNIEXPORT jlong JNICALL
Java_com_limelight_sbs_ClientSbsGpuTimer_nativeGetTimestamp(JNIEnv* env, jclass type, jint id) {
    (void)env;
    (void)type;
    GLuint64 ns = 0;
    get_query_object_ui64((GLuint)id, GL_QUERY_RESULT_EXT, &ns);
    return (jlong)ns;
}
