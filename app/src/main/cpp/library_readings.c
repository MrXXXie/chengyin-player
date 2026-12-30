// Display/search only. Use Android's public ICU implementation of the exact
// Han-Latin; Latin-ASCII rules without parsing the Java rule graph on startup.
#include <jni.h>
#include <unicode/utrans.h>

static UTransliterator *latin;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    const UChar id[] = u"Han-Latin; Latin-ASCII";
    UErrorCode status = U_ZERO_ERROR;
    latin = utrans_openU(id, -1, UTRANS_FORWARD, NULL, 0, NULL, &status);
    if (U_FAILURE(status) || !latin) {
        if (latin) utrans_close(latin);
        latin = NULL;
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *vm, void *reserved) {
    if (latin) utrans_close(latin);
    latin = NULL;
}

// Serialized by LibraryIcu. Fall back to the existing Java transform rather
// than truncate normalized inputs or expanded readings that exceed this cap.
JNIEXPORT jstring JNICALL
Java_dev_localaudio_player_ui_LibraryIcu_convertNative(JNIEnv *env, jobject self, jstring text) {
    enum { CAPACITY = 4096 };
    UChar buffer[CAPACITY];
    int32_t length = (*env)->GetStringLength(env, text);
    if (length >= CAPACITY) return NULL;
    (*env)->GetStringRegion(env, text, 0, length, buffer);
    if ((*env)->ExceptionCheck(env)) return NULL;
    int32_t limit = length;
    UErrorCode status = U_ZERO_ERROR;
    utrans_transUChars(latin, buffer, &length, CAPACITY, 0, &limit, &status);
    if (U_FAILURE(status) || length < 0 || length > CAPACITY) return NULL;
    return (*env)->NewString(env, buffer, length);
}
