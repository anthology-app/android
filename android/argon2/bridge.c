#include <jni.h>
#include <stdint.h>
#include <string.h>
#include "argon2.h"
static void wipe(void *p, size_t n) { volatile unsigned char *b=p; while(n--) *b++=0; }
JNIEXPORT jbyteArray JNICALL Java_com_vysp3r_anthology_PasswordArgon2Engine_deriveNative(JNIEnv *env, jobject self,
    jbyteArray input, jbyteArray saltInput, jint memory, jint iterations, jint lanes, jint type) {
    (void) self;
    if (!input || !saltInput || (*env)->GetArrayLength(env,input)!=32 || (*env)->GetArrayLength(env,saltInput)!=32 ||
        lanes<1 || lanes>64 || memory<8*lanes || memory>262144 || iterations<1 || iterations>256 || (type!=0 && type!=2)) return NULL;
    uint8_t key[32],salt[32],out[32];
    (*env)->GetByteArrayRegion(env,input,0,32,(jbyte*)key);
    (*env)->GetByteArrayRegion(env,saltInput,0,32,(jbyte*)salt);
    if ((*env)->ExceptionCheck(env)) { wipe(key,32);wipe(salt,32);return NULL; }
    int result=argon2_hash(iterations,memory,lanes,key,32,salt,32,out,32,NULL,0,(argon2_type)type,ARGON2_VERSION_13);
    wipe(key,32);wipe(salt,32);
    jbyteArray bytes=NULL;
    if(result==ARGON2_OK) { bytes=(*env)->NewByteArray(env,32); if(bytes) (*env)->SetByteArrayRegion(env,bytes,0,32,(jbyte*)out); }
    wipe(out,32);
    return bytes;
}
