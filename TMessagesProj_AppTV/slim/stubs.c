// TeleStream: what JNI_OnLoad (TMessagesProj/jni/jni.c) calls in the sources slim/native.cmake takes out of the
// library. Their part of the setup (the Java classes and methods their code calls back) has nothing to do without
// that code. Weak, so that the real one is linked instead when its source is put back.
#include <jni.h>

__attribute__((weak)) int videoOnJNILoad(JavaVM *vm, JNIEnv *env) { return JNI_TRUE; }  // gifvideo.cpp (media)

__attribute__((weak)) int ffmpegOnJNILoad(JavaVM *vm, JNIEnv *env) { return JNI_TRUE; }  // ffmpeg_jni.cc (media)

__attribute__((weak)) int tgvoipOnJNILoad(JavaVM *vm, JNIEnv *env) { return JNI_TRUE; }  // voip (calls)
