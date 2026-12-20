#include <stddef.h>
#include <stdlib.h>

typedef void *(*lua_Alloc)(void *ud, void *ptr, size_t osize, size_t nsize);

typedef struct {
  lua_Alloc alloc;
  void *ud;
  int gccount_kb;
  int gccount_b;
} FakeLuaState;

void *fake_base_alloc(void *ud, void *ptr, size_t osize, size_t nsize) {
  (void)ud;
  (void)osize;
  if (nsize == 0) {
    free(ptr);
    return NULL;
  }
  return realloc(ptr, nsize);
}

lua_Alloc lua_getallocf(void *L, void **ud) {
  FakeLuaState *state = (FakeLuaState *)L;
  if (ud) *ud = state->ud;
  return state->alloc;
}

void lua_setallocf(void *L, lua_Alloc f, void *ud) {
  FakeLuaState *state = (FakeLuaState *)L;
  state->alloc = f;
  state->ud = ud;
}

int lua_gc(void *L, int what, ...) {
  FakeLuaState *state = (FakeLuaState *)L;
  if (what == 3) return state->gccount_kb;
  if (what == 4) return state->gccount_b;
  return 0;
}
