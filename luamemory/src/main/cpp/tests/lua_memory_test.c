#include <assert.h>
#include <dlfcn.h>
#include <jni.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>

typedef void *(*lua_Alloc)(void *ud, void *ptr, size_t osize, size_t nsize);

typedef struct {
  lua_Alloc alloc;
  void *ud;
  int gccount_kb;
  int gccount_b;
} FakeLuaState;

extern void *fake_base_alloc(void *ud, void *ptr, size_t osize, size_t nsize);

/* Stub integrity guard controllable by tests. */
static int g_guard_ok = 1;
int meridian_guard_is_ok(void) {
  return g_guard_ok;
}

JNIEXPORT jlong JNICALL Java_com_google_android_accessibility_luamemory_LuaMemory_nativeAttach(
    JNIEnv *env, jclass clazz, jlong state, jlong limit);
JNIEXPORT jboolean JNICALL Java_com_google_android_accessibility_luamemory_LuaMemory_nativeSetEnforced(
    JNIEnv *env, jclass clazz, jlong handle, jboolean enforced);
JNIEXPORT void JNICALL Java_com_google_android_accessibility_luamemory_LuaMemory_nativeFree(
    JNIEnv *env, jclass clazz, jlong handle);

static void test_attach_fails_when_guard_fails(void) {
  FakeLuaState state = { fake_base_alloc, NULL, 1, 0 };
  g_guard_ok = 0;
  jlong handle = Java_com_google_android_accessibility_luamemory_LuaMemory_nativeAttach(
      NULL, NULL, (jlong)(intptr_t)&state, 4096);
  assert(handle == 0);
  g_guard_ok = 1;
}

static void test_attach_rejects_invalid_args(void) {
  FakeLuaState state = { fake_base_alloc, NULL, 1, 0 };
  assert(Java_com_google_android_accessibility_luamemory_LuaMemory_nativeAttach(
      NULL, NULL, 0, 4096) == 0);
  assert(Java_com_google_android_accessibility_luamemory_LuaMemory_nativeAttach(
      NULL, NULL, (jlong)(intptr_t)&state, 0) == 0);
  assert(Java_com_google_android_accessibility_luamemory_LuaMemory_nativeAttach(
      NULL, NULL, (jlong)(intptr_t)&state, -100) == 0);
}

static void test_budget_enforcement_and_free(void) {
  /* Initial Lua memory usage: 1 KB + 24 bytes = 1048 bytes; limit = 2048 bytes. */
  FakeLuaState state = { fake_base_alloc, NULL, 1, 24 };
  jlong handle = Java_com_google_android_accessibility_luamemory_LuaMemory_nativeAttach(
      NULL, NULL, (jlong)(intptr_t)&state, 2048);
  assert(handle != 0);

  /* While not enforced, allocations above limit are allowed (Java host frames). */
  void *p1 = state.alloc(state.ud, NULL, 0, 1500);
  assert(p1 != NULL);
  /* Free p1 so used returns to 1048 bytes. */
  assert(state.alloc(state.ud, p1, 1500, 0) == NULL);

  /* Enable enforcement: was false, now true. */
  assert(Java_com_google_android_accessibility_luamemory_LuaMemory_nativeSetEnforced(
      NULL, NULL, handle, JNI_TRUE) == JNI_FALSE);
  assert(Java_com_google_android_accessibility_luamemory_LuaMemory_nativeSetEnforced(
      NULL, NULL, handle, JNI_TRUE) == JNI_TRUE);

  /* Allocation within remaining budget (1000 bytes -> 2048 total) succeeds. */
  void *p2 = state.alloc(state.ud, NULL, 0, 1000);
  assert(p2 != NULL);

  /* Next allocation exceeds budget -> must return NULL. */
  void *p3 = state.alloc(state.ud, NULL, 0, 1);
  assert(p3 == NULL);

  /* Freeing p2 restores headroom so 500-byte allocation succeeds. */
  assert(state.alloc(state.ud, p2, 1000, 0) == NULL);
  void *p4 = state.alloc(state.ud, NULL, 0, 500);
  assert(p4 != NULL);

  /* Guard failure prevents re-enabling enforcement. */
  assert(Java_com_google_android_accessibility_luamemory_LuaMemory_nativeSetEnforced(
      NULL, NULL, handle, JNI_FALSE) == JNI_TRUE);
  g_guard_ok = 0;
  assert(Java_com_google_android_accessibility_luamemory_LuaMemory_nativeSetEnforced(
      NULL, NULL, handle, JNI_TRUE) == JNI_FALSE);
  g_guard_ok = 1;

  /* Cleanup */
  assert(state.alloc(state.ud, p4, 500, 0) == NULL);
  Java_com_google_android_accessibility_luamemory_LuaMemory_nativeFree(NULL, NULL, handle);
}

int main(void) {
  void *lib = dlopen(LUA_LIBRARY, RTLD_NOW | RTLD_GLOBAL);
  assert(lib != NULL);

  test_attach_fails_when_guard_fails();
  test_attach_rejects_invalid_args();
  test_budget_enforcement_and_free();

  dlclose(lib);
  printf("PASS lua_memory_test\n");
  return 0;
}
