#ifndef FILA_MANUAL_FILAENGINEWGLMANUAL_H
#define FILA_MANUAL_FILAENGINEWGLMANUAL_H

#include "../generated/Types.h"

#ifdef __cplusplus
extern "C" {
#endif

// Creates an OpenGL Engine sharing an existing Windows HGLRC, falling back through
// compatibility-profile and wglShareLists sharing when Filament's default PlatformWGL fails.
FilaEngine* FilaEngine_createSharedOpenGL(void* sharedContext);

// Destroys an Engine created by FilaEngine_createSharedOpenGL and its platform instance.
void FilaEngine_destroySharedOpenGL(FilaEngine* engine);

#ifdef __cplusplus
}
#endif

#endif // FILA_MANUAL_FILAENGINEWGLMANUAL_H
