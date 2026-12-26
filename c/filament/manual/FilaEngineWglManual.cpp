#include "FilaEngineWglManual.h"

#ifdef _WIN32
#include <windows.h>
#include <backend/platforms/PlatformWGL.h>
#include <filament/Engine.h>

#include <cstdio>
#include <mutex>
#include <unordered_map>

namespace bluegl {
int bind();
} // namespace bluegl

namespace {

using PFNWGLCREATECONTEXTATTRIBSARBPROC = HGLRC(WINAPI*)(HDC, HGLRC, const int*);

constexpr int kWglContextMajorVersionArb = 0x2091;
constexpr int kWglContextMinorVersionArb = 0x2092;
constexpr int kWglContextProfileMaskArb = 0x9126;
constexpr int kWglContextCoreProfileBitArb = 0x00000001;
constexpr int kWglContextCompatibilityProfileBitArb = 0x00000002;

class SharedPlatformWGL final : public filament::backend::PlatformWGL {
protected:
    filament::backend::Driver* createDriver(
        void* sharedGLContext,
        const filament::backend::Platform::DriverConfig& driverConfig
    ) override {
        auto shared = static_cast<HGLRC>(sharedGLContext);
        mPfd = {
            sizeof(PIXELFORMATDESCRIPTOR),
            1,
            PFD_DRAW_TO_WINDOW | PFD_SUPPORT_OPENGL | PFD_DOUBLEBUFFER,
            PFD_TYPE_RGBA,
            32,
            0, 0, 0, 0, 0, 0,
            0,
            0,
            0,
            0, 0, 0, 0,
            24,
            8,
            0,
            PFD_MAIN_PLANE,
            0,
            0, 0, 0,
        };

        mHWnd = CreateWindowA(
            "STATIC", "filament-wgl-shared",
            WS_OVERLAPPEDWINDOW,
            0, 0, 1, 1,
            nullptr, nullptr, GetModuleHandleA(nullptr), nullptr
        );
        if (!mHWnd) {
            std::fprintf(stderr, "SharedPlatformWGL: CreateWindowA failed (%lu)\n", GetLastError());
            return nullptr;
        }
        mWhdc = GetDC(mHWnd);
        if (!mWhdc) {
            std::fprintf(stderr, "SharedPlatformWGL: GetDC failed (%lu)\n", GetLastError());
            terminate();
            return nullptr;
        }
        const int pixelFormat = ChoosePixelFormat(mWhdc, &mPfd);
        if (!pixelFormat || !SetPixelFormat(mWhdc, pixelFormat, &mPfd)) {
            std::fprintf(stderr, "SharedPlatformWGL: SetPixelFormat failed (%lu)\n", GetLastError());
            terminate();
            return nullptr;
        }

        HGLRC tempContext = wglCreateContext(mWhdc);
        if (!tempContext || !wglMakeCurrent(mWhdc, tempContext)) {
            std::fprintf(stderr, "SharedPlatformWGL: temp context failed (%lu)\n", GetLastError());
            if (tempContext) wglDeleteContext(tempContext);
            terminate();
            return nullptr;
        }

        auto createContextAttribs = reinterpret_cast<PFNWGLCREATECONTEXTATTRIBSARBPROC>(
            wglGetProcAddress("wglCreateContextAttribsARB")
        );

        const char* strategy = nullptr;
        DWORD lastErr = 0;

        if (createContextAttribs) {
            // Try Core profile (4.5 -> 4.1) first.
            for (int minor = 5; minor >= 1 && !mContext; --minor) {
                mAttribs = {
                    kWglContextMajorVersionArb, 4,
                    kWglContextMinorVersionArb, minor,
                    kWglContextProfileMaskArb, kWglContextCoreProfileBitArb,
                    0,
                };
                mContext = createContextAttribs(mWhdc, shared, mAttribs.data());
                if (mContext) {
                    strategy = "wglCreateContextAttribsARB (Core)";
                } else {
                    lastErr = GetLastError();
                }
            }
            // Fall back to Compatibility profile (4.5 -> 4.1, then 3.3).
            for (int minor = 5; minor >= 1 && !mContext; --minor) {
                mAttribs = {
                    kWglContextMajorVersionArb, 4,
                    kWglContextMinorVersionArb, minor,
                    kWglContextProfileMaskArb, kWglContextCompatibilityProfileBitArb,
                    0,
                };
                mContext = createContextAttribs(mWhdc, shared, mAttribs.data());
                if (mContext) {
                    strategy = "wglCreateContextAttribsARB (Compatibility)";
                } else {
                    lastErr = GetLastError();
                }
            }
            if (!mContext) {
                mAttribs = {
                    kWglContextMajorVersionArb, 3,
                    kWglContextMinorVersionArb, 3,
                    kWglContextProfileMaskArb, kWglContextCompatibilityProfileBitArb,
                    0,
                };
                mContext = createContextAttribs(mWhdc, shared, mAttribs.data());
                if (mContext) {
                    strategy = "wglCreateContextAttribsARB (3.3 Compatibility)";
                } else {
                    lastErr = GetLastError();
                }
            }
        }

        // Last resort: legacy context + wglShareLists (matches Skiko's plain wglCreateContext).
        if (!mContext && shared) {
            HGLRC legacy = wglCreateContext(mWhdc);
            if (legacy) {
                wglMakeCurrent(nullptr, nullptr);
                if (wglShareLists(shared, legacy)) {
                    mContext = legacy;
                    mAttribs.clear();
                    strategy = "wglCreateContext + wglShareLists";
                } else {
                    lastErr = GetLastError();
                    wglDeleteContext(legacy);
                }
            } else {
                lastErr = GetLastError();
            }
        }

        if (mContext) {
            std::fprintf(stderr, "SharedPlatformWGL: shared context created via %s\n", strategy);
        } else {
            std::fprintf(stderr, "SharedPlatformWGL: all sharing strategies failed (lastErr=%lu / 0x%08lX)\n", lastErr, lastErr);
            wglMakeCurrent(nullptr, nullptr);
            wglDeleteContext(tempContext);
            terminate();
            return nullptr;
        }

        // Populate PlatformWGL's extra context pool; createContext(true) indexes mAdditionalContexts directly.
        for (int i = 0; i < SHARED_CONTEXT_NUM; ++i) {
            HGLRC extra = nullptr;
            if (createContextAttribs && !mAttribs.empty()) {
                extra = createContextAttribs(mWhdc, mContext, mAttribs.data());
            } else {
                extra = wglCreateContext(mWhdc);
                if (extra && !wglShareLists(mContext, extra)) {
                    wglDeleteContext(extra);
                    extra = nullptr;
                }
            }
            if (extra) {
                utils::LockGuard const lock(mAdditionalContextsLock);
                mAdditionalContexts.push_back(extra);
            }
        }

        wglMakeCurrent(nullptr, nullptr);
        wglDeleteContext(tempContext);

        if (!wglMakeCurrent(mWhdc, mContext)) {
            std::fprintf(stderr, "SharedPlatformWGL: wglMakeCurrent(mContext) failed (%lu)\n", GetLastError());
            terminate();
            return nullptr;
        }

        if (bluegl::bind() != 0) {
            std::fprintf(stderr, "SharedPlatformWGL: bluegl::bind failed\n");
            terminate();
            return nullptr;
        }

        return filament::backend::OpenGLPlatform::createDefaultDriver(this, sharedGLContext, driverConfig);
    }
};

std::mutex gSharedPlatformsMutex;
std::unordered_map<filament::Engine*, SharedPlatformWGL*> gSharedPlatforms;

} // namespace

extern "C" {

FilaEngine* FilaEngine_createSharedOpenGL(void* sharedContext) {
    if (!sharedContext) return nullptr;
    auto* platform = new SharedPlatformWGL();
    filament::Engine* engine = filament::Engine::Builder()
        .backend(filament::backend::Backend::OPENGL)
        .platform(platform)
        .sharedContext(sharedContext)
        .build();
    if (!engine) {
        delete platform;
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(gSharedPlatformsMutex);
    gSharedPlatforms[engine] = platform;
    return reinterpret_cast<FilaEngine*>(engine);
}

void FilaEngine_destroySharedOpenGL(FilaEngine* engine) {
    if (!engine) return;
    auto* cppEngine = reinterpret_cast<filament::Engine*>(engine);
    SharedPlatformWGL* platform = nullptr;
    {
        std::lock_guard<std::mutex> lock(gSharedPlatformsMutex);
        auto it = gSharedPlatforms.find(cppEngine);
        if (it != gSharedPlatforms.end()) {
            platform = it->second;
            gSharedPlatforms.erase(it);
        }
    }
    filament::Engine::destroy(&cppEngine);
    delete platform;
}

} // extern "C"

#else

extern "C" {
FilaEngine* FilaEngine_createSharedOpenGL(void*) { return nullptr; }
void FilaEngine_destroySharedOpenGL(FilaEngine*) {}
}

#endif // _WIN32
