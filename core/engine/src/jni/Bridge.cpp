#include <android/native_window_jni.h>
#include <jni.h>

#ifdef FILMKIT_HDR
// HDR 相关 JNI（SDR base 提取）依赖 libultrahdr；FILMKIT_HDR=OFF 时整段不编译，
// 否则默认构建会因找不到头文件而失败（third_party 不在 include path 里）。
#include "ultrahdr_api.h"
#endif

#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "../gl/Capabilities.h"
#include "../gl/EglCore.h"
#include "../log/Logger.h"
// v0.12.24：native 崩溃取证。相册偶发闪退一直查不到，因为 Java 的
// uncaughtExceptionHandler 抓不到信号级崩溃 —— SIGSEGV/SIGABRT 会直接杀掉进程，
// 连 Logger 的 fwrite 缓冲都来不及刷（20261022(7) 的日志就停在半行）。
#include <fcntl.h>
#include <signal.h>
#include <unistd.h>
#include "../render/FrameRenderer.h"
#include "../film/EngineRegistry.h"
#include "../film/spektrafilm/Profile.h"
#include "../film/spektrafilm/OutputGamut.h"
#if defined(FILMKIT_VULKAN_HANATOS)
#include "../film/spektrafilm/HanatosVulkan.h"
#endif
#include "../spike/SpikeFftMerge.h"
#include "../spike/SpikePass.h"

// JNI 桥：
//  - 日志/能力/spike：任意线程（detect/spike 需持有 GL 上下文，当前在 GLSurfaceView 线程调用）
//  - engine*：必须全部在 RenderClient 渲染线程调用（EGL 上下文 per-thread current）

using filmkit::Capabilities;
using filmkit::detectCapabilities;
using filmkit::EglCore;
using filmkit::FilmParams;
using filmkit::FrameRenderer;
using filmkit::jsonEscape;
using filmkit::Logger;
using filmkit::LogLevel;
using filmkit::runSpikePass;
using filmkit::runSpikeFftMerge;

extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeSupportsSpektrafilmVulkan(JNIEnv*, jobject) {
#if defined(FILMKIT_VULKAN_HANATOS)
  return filmkit::spektrafilm::supportsHanatosVulkan() ? JNI_TRUE : JNI_FALSE;
#else
  return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeLoadSpektrafilmProfile(JNIEnv* env, jobject, jbyteArray data) {
  if (!data) return JNI_FALSE;
  const auto length = env->GetArrayLength(data);
  if (length <= 0 || length > 64 * 1024 * 1024) return JNI_FALSE;
  try {
    std::vector<std::byte> bytes(static_cast<std::size_t>(length));
    env->GetByteArrayRegion(data, 0, length, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) return JNI_FALSE;
    std::string error;
    const bool ok = filmkit::spektrafilm::installNegativeProfile(bytes, &error);
    Logger::instance().log(ok ? LogLevel::kInfo : LogLevel::kError, "engine", "spektrafilm.profile",
        "{\"ok\":" + std::string(ok ? "true" : "false") + ",\"bytes\":" +
        std::to_string(length) + ",\"error\":\"" + jsonEscape(error) + "\"}");
    return ok ? JNI_TRUE : JNI_FALSE;
  } catch (const std::exception&) {
    return JNI_FALSE;
  }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeInstallScanCam16Lut(JNIEnv*, jobject, jint fd, jlong offset, jlong length) {
  return filmkit::spektrafilm::installScanCam16Lut(fd, offset, length) ? JNI_TRUE : JNI_FALSE;
}

#ifndef GL_TEXTURE_EXTERNAL_OES
#define GL_TEXTURE_EXTERNAL_OES 0x8D65
#endif

namespace {

std::string toStd(JNIEnv* env, jstring s) {
  if (!s) return {};
  const char* p = env->GetStringUTFChars(s, nullptr);
  std::string r = p ? p : "";
  if (p) env->ReleaseStringUTFChars(s, p);
  return r;
}

jstring toJString(JNIEnv* env, const std::string& s) {
  return env->NewStringUTF(s.c_str());
}

// ── native 崩溃取证（v0.12.24）──────────────────────────────────────────────
// 只用 async-signal-safe 的 open/write/close + backtrace_symbols_fd；
// 信号上下文里不能做任何分配（printf / Logger / std::string 都是禁忌）。
static char g_crash_path[600] = {0};

static void crashWriteLong(int fd, long v) {
  char b[24];
  int i = 0;
  if (v < 0) { (void)!write(fd, "-", 1); v = -v; }
  if (v == 0) { (void)!write(fd, "0", 1); return; }
  while (v > 0 && i < 23) { b[i++] = static_cast<char>('0' + (v % 10)); v /= 10; }
  while (i > 0) (void)!write(fd, &b[--i], 1);
}

static void crashSignalHandler(int sig, siginfo_t* info, void* /*uc*/) {
  if (g_crash_path[0] != '\0') {
    const int fd = open(g_crash_path, O_WRONLY | O_CREAT | O_APPEND, 0600);
    if (fd >= 0) {
      const char* head = "{\"event\":\"app.native_crash\",\"signal\":";
      (void)!write(fd, head, std::strlen(head));
      crashWriteLong(fd, sig);
      const char* mid = ",\"faultAddr\":";
      (void)!write(fd, mid, std::strlen(mid));
      crashWriteLong(fd, reinterpret_cast<long>(info ? info->si_addr : nullptr));
      // ⚠ 不在这里取堆栈：Android NDK **没有** glibc 的 execinfo.h/backtrace()，
      // `_Unwind_Backtrace` 又不是 async-signal-safe。信号号 + 故障地址已足以区分
      // 崩溃类型（SIGSEGV=非法访存 / SIGABRT=断言或未捕获 C++ 异常 / SIGBUS=对齐或映射），
      // 配合"崩在哪个操作上"就能把范围缩到具体模块，再单独加打印去精确定位。
      const char* tail = "\n";
      (void)!write(fd, tail, 1);
      close(fd);
    }
  }
  signal(sig, SIG_DFL);   // 交回默认处理，让系统照常产 tombstone
  raise(sig);
}

static void installCrashHandler(const std::string& dir) {
  if (!dir.empty()) {
    const std::string path = dir + "/native-crash.txt";
    if (path.size() < sizeof(g_crash_path)) {
      std::memcpy(g_crash_path, path.c_str(), path.size() + 1);
    }
  }
  struct sigaction sa;
  std::memset(&sa, 0, sizeof(sa));
  sa.sa_sigaction = crashSignalHandler;
  sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
  sigemptyset(&sa.sa_mask);
  for (int sig : {SIGSEGV, SIGABRT, SIGBUS, SIGILL, SIGFPE}) {
    sigaction(sig, &sa, nullptr);
  }
}

// 引擎单实例（M1：单相机会话；多实例随多会话需求引入）
EglCore& engineEgl() {
  static EglCore egl;
  return egl;
}
FrameRenderer* g_renderer = nullptr;
EGLSurface g_win_surface = EGL_NO_SURFACE;
EGLSurface g_pb_surface = EGL_NO_SURFACE;
ANativeWindow* g_window = nullptr;
unsigned int g_oes_tex = 0;

// ── 拍照侧引擎（v0.10.85）：独立线程 + 独立 EGL context + 独立 FrameRenderer ──
// 起因（真机）：预览与拍照共用一个渲染线程/context 时，拍照那条 1.6~3.4s 的
// 合成链把预览帧的 updateTexImage 全排在它后面 —— "拍完挪手机画面完全冻住
// 1~2 秒"。PhotonCamera 正是每个后处理器各自 eglCreateContext
// （GlesMgcRawSpatialStacker / GlesMgcRawBaseFrameSelector / OglBokehProcessor
// 均可查证），预览线程因此不受影响。
// 拍照链的输入是 CPU 侧 4 帧 ByteBuffer、输出是读回的 RGBA，**全程不碰预览
// 纹理**，所以两侧天然隔离，不需要 PC 那套 context 共享。
// v0.10.83 曾按此实现后在真机崩溃+丢照片（stop 时旧线程仍在跑合成，Kotlin
// 侧已置空 handler → 新线程复用同一 g_renderer_still → 并发/释放后使用）。
// 本版把生命周期钉死：**只有 start，没有 stop**（线程常驻、实例常驻），
// 且全部调用都排在同一条 Handler 队列上串行 —— 不存在"杀掉正在跑 GL 的线程"
// 的路径（Kotlin 侧见 StillRenderClient）。
EglCore& stillEgl() {
  static EglCore egl;
  return egl;
}
// 拍照实例指针必须原子（v0.10.85 审查 R3）：它在拍照线程写（nativeStillStart），
// 却在预览线程读（nativeEngineSetLut 下发 LUT）—— 非原子就是形式上的 data race。
// 指针本身原子化即可：实例只创建、从不销毁，不存在"读到已释放实例"的窗口。
std::atomic<FrameRenderer*> g_renderer_still{nullptr};
// v0.12.70：测光接管快照 —— 静拍实例是懒创建的，只设「当前存在」的实例会让
// 后建实例回默认 false（真机实证：点测光下 aeEv 仍 0.22/1.268，成片被补回默认观感）。
std::atomic<bool> g_meter_manual{false};
std::atomic<float> g_meter_focus_x{-1.0f};
std::atomic<float> g_meter_focus_y{-1.0f};

// 本线程**最后一次** submit 用的是哪个实例（v0.11.50）。
// 为什么需要：gainmap 读回必须在 submit 的**同一线程**紧接着调用，但拍照走的是
// 独立实例 g_renderer_still（`use_still=true`）而不是 g_renderer。用错实例会读到
// 空纹理 —— 真机实测：`nativeReadGainmap` 用 g_renderer 时 gainmap 恒为 null，
// HDR 静默不生效（日志 `photo.encode hdr=none`，不报任何错）。
// thread_local 而不是全局：预览线程与拍照线程各记各的，互不干扰。
thread_local FrameRenderer* t_last_submit = nullptr;
EGLSurface g_still_surface = EGL_NO_SURFACE;

// 单帧 YUV 解码矩阵（0=BT.601 / 1=BT.709）：改成进程级快照后，设置页在主线程
// 调 nativeEngineSetYuvMatrix 不再直接碰 g_renderer（那与预览线程 delete
// g_renderer 是 UAF，v0.10.85 审查 R4）；实际下发在 nativeEngineStart 里。
std::atomic<int> g_yuv_matrix{0};

// burst 序号（native 侧自增）：把 raw.render / render.burst_done 等日志按"第几张"
// 串起来，连拍时"第三张按不动"才能归因（v0.10.85 审查 P2）。
std::atomic<int> g_burst_seq{0};

// ── NN 推理回桥（v0.10.102）：C++ → NnInferEngine.inferTile ─────────────
// 契约：g_nn.env 在**每次** nativeEngineSubmitRaw/Burst 入口刷新为当前线程的
// JNIEnv —— nnBridgeInfer 只会发生在同一条 native 调用栈内
//（FrameRenderer::runNnPass 的 tile 循环），env 必然有效。jclass 持 global ref，
// tile 缓冲地址由 NnInferEngine 常驻 direct buffer 提供（getBufs 一次性取回）。
struct NnBridge {
  JNIEnv* env = nullptr;
  jclass cls = nullptr;         // global ref
  jmethodID m_infer = nullptr;  // ()I
  jmethodID m_info = nullptr;   // ()Ljava/lang/String;
  jmethodID m_bufs = nullptr;   // ()[Ljava/nio/ByteBuffer;
  float* in_addr = nullptr;
  float* out_addr = nullptr;
  char del_buf[8] = {0};        // delegateInfo 的 C 字符串缓存
  bool tried = false;
  bool ready = false;
};
NnBridge g_nn;

void nnBridgeRefreshDelegate(JNIEnv* env);

bool nnBridgeInit(JNIEnv* env) {
  if (g_nn.ready) return true;
  if (g_nn.tried) return false;
  g_nn.tried = true;
  jclass lc = env->FindClass("com/filmkit/app/nn/NnInferEngine");
  if (lc == nullptr || env->ExceptionCheck()) {
    env->ExceptionClear();
    return false;
  }
  g_nn.cls = static_cast<jclass>(env->NewGlobalRef(lc));
  env->DeleteLocalRef(lc);
  if (!g_nn.cls) return false;
  g_nn.m_infer = env->GetStaticMethodID(g_nn.cls, "inferTile", "()I");
  g_nn.m_info =
      env->GetStaticMethodID(g_nn.cls, "delegateInfo", "()Ljava/lang/String;");
  g_nn.m_bufs =
      env->GetStaticMethodID(g_nn.cls, "getBufs", "()[Ljava/nio/ByteBuffer;");
  if (!g_nn.m_infer || !g_nn.m_info || !g_nn.m_bufs || env->ExceptionCheck()) {
    env->ExceptionClear();
    return false;
  }
  auto bufs = static_cast<jobjectArray>(
      env->CallStaticObjectMethod(g_nn.cls, g_nn.m_bufs));
  if (bufs == nullptr || env->ExceptionCheck()) {
    env->ExceptionClear();
    return false;
  }
  jobject inb = env->GetObjectArrayElement(bufs, 0);
  jobject outb = env->GetObjectArrayElement(bufs, 1);
  g_nn.in_addr =
      inb ? static_cast<float*>(env->GetDirectBufferAddress(inb)) : nullptr;
  g_nn.out_addr =
      outb ? static_cast<float*>(env->GetDirectBufferAddress(outb)) : nullptr;
  if (inb) env->DeleteLocalRef(inb);
  if (outb) env->DeleteLocalRef(outb);
  env->DeleteLocalRef(bufs);
  g_nn.ready = g_nn.in_addr != nullptr && g_nn.out_addr != nullptr;
  return g_nn.ready;
}

// FrameRenderer 的 NnInferFn：拷入 tile → 阻塞推理 → 拷出结果。
// 失败（Java 侧错误码 / 异常 / 未就绪）返回 false，调用方整张回退 P0 原链。
bool nnBridgeInfer(const float* in, float* out) {
  // 首次调用时初始化桥（FindClass/getBufs 在拍照线程的调用栈内，env 有效）——
  // 0.10.102 真机教训：只检查 ready 却从不 init，NN 整轮静默回退
  if (!g_nn.env) return false;
  if (!g_nn.ready && !nnBridgeInit(g_nn.env)) return false;
  constexpr size_t kTileBytes = static_cast<size_t>(512) * 512 * 4 * sizeof(float);
  std::memcpy(g_nn.in_addr, in, kTileBytes);
  const jint r = g_nn.env->CallStaticIntMethod(g_nn.cls, g_nn.m_infer);
  if (g_nn.env->ExceptionCheck()) {
    g_nn.env->ExceptionClear();
    return false;
  }
  if (r != 0) return false;
  std::memcpy(out, g_nn.out_addr, kTileBytes);
  // 首次成功后缓存 delegate 串（nnBridgeInfo 的返回值）
  if (g_nn.del_buf[0] == 0) nnBridgeRefreshDelegate(g_nn.env);
  return true;
}

// FrameRenderer 的 NnInfoFn：返回缓存的 delegate 串（"gpu"/"cpu"）。
const char* nnBridgeInfo() { return g_nn.del_buf; }

void nnBridgeRefreshDelegate(JNIEnv* env) {
  if (!g_nn.ready || !g_nn.m_info) return;
  auto s = static_cast<jstring>(
      env->CallStaticObjectMethod(g_nn.cls, g_nn.m_info));
  if (s != nullptr && !env->ExceptionCheck()) {
    const char* p = env->GetStringUTFChars(s, nullptr);
    if (p) {
      std::snprintf(g_nn.del_buf, sizeof(g_nn.del_buf), "%s", p);
      env->ReleaseStringUTFChars(s, p);
    }
  } else {
    env->ExceptionClear();
  }
  if (s) env->DeleteLocalRef(s);
}

int64_t nowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

// 3D LUT 进程级快照：拍照侧实例是**后建**的，必须能补齐当前风格层 ——
// 否则独立线程拍出的照片会静默丢掉 LUT（画质红线，v0.10.83 的隐藏回归）。
std::mutex g_lut_mu;
std::vector<float> g_lut_data;   // RGB 交错（.cube 顺序，红最快）
int g_lut_size = 0;
float g_lut_dmin[3] = {0.0f, 0.0f, 0.0f};
float g_lut_dmax[3] = {1.0f, 1.0f, 1.0f};

// 把当前 LUT 快照下发到指定实例（setLut 内部有锁 + dirty 标志，
// 任意线程可调；纹理上传发生在该实例自己的渲染线程）。
void applyLutSnapshot(FrameRenderer* r) {
  if (!r) return;
  std::lock_guard<std::mutex> lk(g_lut_mu);
  if (g_lut_size <= 1 || g_lut_data.empty()) {
    r->setLut(nullptr, 0, nullptr, nullptr);
  } else {
    r->setLut(g_lut_data.data(), g_lut_size, g_lut_dmin, g_lut_dmax);
  }
}

// 成片 RGBA 交回 Java（v0.10.86 OOM 防护）。
// NewByteArray/SetByteArrayRegion 在 Java 堆不足时会**留下一个待决的
// OutOfMemoryError**。带着 pending exception 返回 Kotlin 后，紧接着的任何 JNI
// 调用（或 ART 的 JNI 校验）都会直接 abort —— 真机 2026-10-01 11:22:59 实测：
// SIGABRT in FilmStill，Java 崩溃捕获根本没机会写 crash-latest.txt，现场只能靠
// tombstone。这里清掉异常并返回 nullptr：照片这一张失败，但进程活着、日志有记录。
jbyteArray rgbaToJavaArray(JNIEnv* env, const std::vector<uint8_t>& rgba) {
  const jsize n = static_cast<jsize>(rgba.size());
  jbyteArray out = env->NewByteArray(n);
  if (out != nullptr && !env->ExceptionCheck()) {
    env->SetByteArrayRegion(out, 0, n,
                            reinterpret_cast<const jbyte*>(rgba.data()));
  }
  if (out == nullptr || env->ExceptionCheck()) {
    env->ExceptionClear();
    Logger::instance().log(LogLevel::kError, "engine", "render.oom_drop",
                           "{\"bytes\":" + std::to_string(rgba.size()) + "}");
    return nullptr;
  }
  return out;
}

FilmParams paramsFromJava(JNIEnv* env, jdoubleArray film) {
  FilmParams p;
  if (film) {
    const jsize n = env->GetArrayLength(film);
    std::vector<double> v(static_cast<size_t>(n));
    env->GetDoubleArrayRegion(film, 0, n, v.data());
    p.fromDoubles(v.data(), n);
  }
  return p;
}

struct PreviewRecipeCache {
  jobject profile = nullptr;
  jobject response = nullptr;
  jobject options = nullptr;
  std::shared_ptr<const filmkit::spektrafilm::NegativeRenderParams> params;

  void clear(JNIEnv* env) {
    env->DeleteGlobalRef(profile);
    env->DeleteGlobalRef(response);
    env->DeleteGlobalRef(options);
    profile = response = options = nullptr;
    params.reset();
  }

  bool matches(JNIEnv* env, jobject p, jobject r, jobject o) const {
    return params && env->IsSameObject(profile, p) &&
        env->IsSameObject(response, r) && env->IsSameObject(options, o);
  }
};

thread_local PreviewRecipeCache t_preview_recipe;

struct DigitalRecipeCache {
  std::vector<std::byte> bytes;
  std::vector<double> options;
  std::shared_ptr<const filmkit::digital::RenderParams> params;
};
thread_local DigitalRecipeCache t_digital_recipe;

bool prepareDigitalCapture(JNIEnv* env, FrameRenderer* renderer, jbyteArray profile,
                           jbyteArray response, jdoubleArray options, bool preview) {
  renderer->setDigitalProfile({});
  try {
    const jsize count = profile ? env->GetArrayLength(profile) : 0;
    if (count < 40 || count > 32 * 1024 * 1024 || !response ||
        env->GetArrayLength(response) != 0 || !options ||
        (env->GetArrayLength(options) != 3 && env->GetArrayLength(options) != 12 &&
         env->GetArrayLength(options) != 15))
      throw std::runtime_error("digital requires FKD1/FKM1/FKA1, empty response and valid options");
    std::vector<std::byte> bytes(count);
    std::vector<double> values(env->GetArrayLength(options));
    env->GetByteArrayRegion(profile, 0, count, reinterpret_cast<jbyte*>(bytes.data()));
    env->GetDoubleArrayRegion(options, 0, values.size(), values.data());
    filmkit::digital::Options parsed;
    if (env->ExceptionCheck() || !filmkit::digital::parseOptions(values, parsed))
      throw std::runtime_error("invalid digital options");
    // Compare content, including mutations to an existing Java array. The cached
    // native profile and options are immutable snapshots, owned by this thread.
    if (preview && t_digital_recipe.params && t_digital_recipe.bytes == bytes &&
        t_digital_recipe.options == values) {
      renderer->setDigitalProfile(t_digital_recipe.params);
      return true;
    }
    std::string error;
    const auto loaded = preview && t_digital_recipe.bytes == bytes && t_digital_recipe.params
        ? t_digital_recipe.params->profile : filmkit::digital::loadProfile(bytes, &error);
    if (!loaded) throw std::runtime_error(error);
    if (loaded->firmware && !parsed.hasCameraTransform)
      throw std::runtime_error("M9 firmware requires same-frame camera transform");
    if (parsed.m9Flags && !loaded->firmware)
      throw std::runtime_error("M9 native recipe requires a firmware profile");
    if ((parsed.m9Flags & filmkit::digital::M9Sharpening) && loaded->m9SharpTables.empty())
      throw std::runtime_error("M9 native sharpening tables missing");
    auto configured = std::make_shared<filmkit::digital::RenderParams>();
    configured->profile = loaded;
    configured->options = parsed;
    if (preview) t_digital_recipe = {std::move(bytes), values, configured};
    renderer->setDigitalProfile(std::move(configured));
    return true;
  } catch (const std::exception& e) {
    t_digital_recipe = {};
    Logger::instance().log(LogLevel::kError, "engine", "digital.capture_config_failed",
        "{\"error\":\"" + jsonEscape(e.what()) + "\"}");
    return false;
  }
}


bool prepareSpectralCapture(JNIEnv* env, FrameRenderer* renderer, const FilmParams& film,
                            jbyteArray profile, jbyteArray response, jdoubleArray options,
                            bool preview = false) {
  const auto slot = std::lround(film.engine_slot);
  if (slot == filmkit::kDigitalSlot) {
    renderer->setSpektrafilmProfile({});
    return prepareDigitalCapture(env, renderer, profile, response, options, preview);
  }
  renderer->setDigitalProfile({});
  if (slot != filmkit::kSpektrafilmSlot) {
    renderer->setSpektrafilmProfile({});
    return true;
  }
  if (preview && t_preview_recipe.matches(env, profile, response, options)) {
    renderer->setSpektrafilmProfile(t_preview_recipe.params);
    return true;
  }
  renderer->setSpektrafilmProfile({});
  try {
    const auto read = [&](jbyteArray data) {
      const jsize n = data ? env->GetArrayLength(data) : 0;
      if (n <= 0 || n > 32 * 1024 * 1024) throw std::runtime_error("missing spectral asset");
      std::vector<std::byte> bytes(n);
      env->GetByteArrayRegion(data, 0, n, reinterpret_cast<jbyte*>(bytes.data()));
      return bytes;
    };
    const auto bytes = read(profile), table = read(response);
    std::string error;
    const auto loaded = filmkit::spektrafilm::loadNegativeProfile(bytes, &error, table);
    if (!loaded) throw std::runtime_error(error);
    const jsize optionCount = options ? env->GetArrayLength(options) : 0;
    if (optionCount != 12 && optionCount != 13) throw std::runtime_error("missing spectral options");
    std::array<double, 13> values{};
    env->GetDoubleArrayRegion(options, 0, optionCount, values.data());
    auto configured = std::make_shared<filmkit::spektrafilm::NegativeRenderParams>(*loaded);
    if (env->ExceptionCheck() || (values[12] != 0.0 && values[12] != 1.0) ||
        !filmkit::spektrafilm::applyRenderOptions(*configured, std::span(values).first<12>()))
      throw std::runtime_error("invalid spectral options");
#if defined(FILMKIT_VULKAN_HANATOS)
    configured->vulkanReadback = values[12] == 1.0;
#endif
    if (preview) {
      t_preview_recipe.clear(env);
      t_preview_recipe.profile = env->NewGlobalRef(profile);
      if (t_preview_recipe.profile) t_preview_recipe.response = env->NewGlobalRef(response);
      if (t_preview_recipe.response) t_preview_recipe.options = env->NewGlobalRef(options);
      if (t_preview_recipe.options) {
        t_preview_recipe.params = configured;
      } else {
        t_preview_recipe.clear(env);
        if (env->ExceptionCheck()) env->ExceptionClear();
      }
    }
    renderer->setSpektrafilmProfile(std::move(configured));
    return true;
  } catch (const std::exception& e) {
    Logger::instance().log(LogLevel::kError, "engine", "spektrafilm.capture_config_failed",
        "{\"error\":\"" + jsonEscape(e.what()) + "\"}");
    return false;
  }
}

}  // namespace

// ── 日志 / 能力 / spike（M0）──────────────────────────────────────────

extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeInitLogger(JNIEnv* env, jobject,
                                                   jstring dir) {
  const std::string d = toStd(env, dir);
  const bool ok = Logger::instance().init(d);
  installCrashHandler(d);   // v0.12.24：native 崩溃取证（此时目录已确定）
  return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeAppendLog(JNIEnv* env, jobject,
                                                  jint level, jstring module,
                                                  jstring event,
                                                  jstring kv_json) {
  Logger::instance().log(static_cast<LogLevel>(level), toStd(env, module),
                         toStd(env, event), toStd(env, kv_json));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_filmkit_app_EngineBridge_nativeRecentLogs(JNIEnv* env, jobject,
                                                   jint max_lines) {
  return toJString(env, Logger::instance().recentLines(max_lines));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeFlushLogs(JNIEnv*, jobject) {
  return Logger::instance().flush() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_filmkit_app_EngineBridge_nativeDetectCapabilities(JNIEnv* env,
                                                           jobject) {
  const Capabilities caps = detectCapabilities();
  Logger::instance().log(LogLevel::kInfo, "engine", "caps.detected",
                         caps.toJson());
  return toJString(env, caps.toJson());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_filmkit_app_EngineBridge_nativeRunSpike(JNIEnv* env, jobject, jint w,
                                                 jint h, jint iters,
                                                 jboolean use_compute) {
  const filmkit::SpikeResult r =
      runSpikePass(w, h, iters, use_compute == JNI_TRUE);
  return toJString(env, r.toJson());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_filmkit_app_EngineBridge_nativeRunFftSpike(JNIEnv* env, jobject, jint w,
                                                    jint h, jint iters,
                                                    jboolean overlap,
                                                    jint variant) {
  const filmkit::FftSpikeResult r =
      runSpikeFftMerge(w, h, iters, overlap == JNI_TRUE, variant);
  return toJString(env, r.toJson());
}

// ── 相机引擎（M1：SurfaceTexture + OES，参照 PhotonCamera 路径）──────

extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineStart(JNIEnv* env, jobject,
                                                    jobject surface) {
  // 0.13.18：预览 context 请求 HIGH（EGL_IMG_context_priority）；不支持/失败回退
  // 默认 MEDIUM —— 与 still 的 LOW 形成两侧优先级差，拍照处理期间预览 job 先跑。
  if (!engineEgl().init(/*background=*/false, /*high=*/true)) return JNI_FALSE;

  if (g_renderer == nullptr) {
    g_renderer = new FrameRenderer();
    // v0.12.70：新建预览实例补齐测光快照（切镜头/重建后不丢状态）
    g_renderer->setMeterManual(g_meter_manual.load());
    g_renderer->setMeterFocusPoint(g_meter_focus_x.load(), g_meter_focus_y.load());
  }
  if (g_window) {
    ANativeWindow_release(g_window);
    g_window = nullptr;
  }
  g_window = ANativeWindow_fromSurface(env, surface);
  if (!g_window) return JNI_FALSE;

  if (g_win_surface != EGL_NO_SURFACE) {
    engineEgl().destroySurface(g_win_surface);
    g_win_surface = EGL_NO_SURFACE;
  }
  g_win_surface = engineEgl().createWindowSurface(g_window);
  if (g_win_surface == EGL_NO_SURFACE) return JNI_FALSE;
  if (!engineEgl().makeCurrent(g_win_surface)) return JNI_FALSE;

  // 渲染器随 start 重建（stop 时已 release+delete，program 需重新编译）
  if (!g_renderer->init()) {
    Logger::instance().log(LogLevel::kError, "engine", "engine.init_failed",
                           "{}");
    return JNI_FALSE;
  }
  // LUT 是进程级设置（v0.10.85）：实例重建后补齐当前风格层。Kotlin 侧
  // 预览就绪时也会重传，这里是第二道保险。
  applyLutSnapshot(g_renderer);
  // YUV 解码矩阵同理（v0.10.85，审查 R4）：设置页只写快照，这里下发。
  g_renderer->setYuvMatrix(g_yuv_matrix.load());
  Logger::instance().log(
      LogLevel::kInfo, "engine", "engine.start",
      "{\"w\":" + std::to_string(ANativeWindow_getWidth(g_window)) +
          ",\"h\":" + std::to_string(ANativeWindow_getHeight(g_window)) +
          ",\"eglRequested\":" + std::to_string(engineEgl().requestedPriority()) +
          ",\"eglActual\":" + std::to_string(engineEgl().actualPriority()) + "}");
  return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineStop(JNIEnv* env, jobject) {
  t_preview_recipe.clear(env);
  t_digital_recipe = {};
  // 渲染器重建放回 start：release 需 current context，stop 时临时挂 pbuffer
  if (g_renderer) {
    if (g_pb_surface == EGL_NO_SURFACE) {
      g_pb_surface = engineEgl().createPbufferSurface(1, 1);
    }
    engineEgl().makeCurrent(g_pb_surface);
    g_renderer->release();
    delete g_renderer;
    g_renderer = nullptr;
  }
  if (g_win_surface != EGL_NO_SURFACE) {
    engineEgl().destroySurface(g_win_surface);
    g_win_surface = EGL_NO_SURFACE;
  }
  engineEgl().makeCurrent(EGL_NO_SURFACE);
  if (g_window) {
    ANativeWindow_release(g_window);
    g_window = nullptr;
  }
  Logger::instance().log(LogLevel::kInfo, "engine", "engine.stop", "{}");
}

// 拍照渲染线程的引擎初始化（v0.10.85）：在**调用线程**上建独立 context，挂
// 1×1 pbuffer（拍照链只渲染到自己的 FBO，不上屏，不需要 window surface），
// 并建独立 FrameRenderer。必须由 still 渲染线程自己调用 —— EGL context 是
// per-thread current 的。
// 幂等：已就绪时只重新 makeCurrent（线程复用后 current 可能漂移），不重建实例
// —— 重建会丢掉 LUT/程序，且与本函数"只 start 不 stop"的生命周期约定一致。
extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeStillStart(JNIEnv*, jobject) {
  if (!stillEgl().init(true)) return JNI_FALSE;
  if (g_still_surface == EGL_NO_SURFACE) {
    g_still_surface = stillEgl().createPbufferSurface(1, 1);
  }
  if (g_still_surface == EGL_NO_SURFACE) return JNI_FALSE;
  if (!stillEgl().makeCurrent(g_still_surface)) return JNI_FALSE;
  if (g_renderer_still.load() == nullptr) {
    FrameRenderer* r = new FrameRenderer();
    if (!r->init()) {
      delete r;
      Logger::instance().log(LogLevel::kError, "engine",
                             "engine.still_init_failed", "{}");
      return JNI_FALSE;  // 调用方（Kotlin）回退预览线程
    }
    g_renderer_still.store(r);
    // 0.13.24：标记拍照实例 —— 只有它做条带 + fence 窗口（预览链单次 draw）
    r->setStillContext(true);
    // 补齐风格层：后建实例默认没有 LUT，不补就是"照片少一层"的静默回归
    applyLutSnapshot(g_renderer_still.load());
    // YUV 解码矩阵同理（v0.10.93 补齐）：快照在 nativeEngineSetYuvMatrix 里写，
    // 这里不下发的话 BT.709 视频会被按 BT.601 解码（色偏）。幂等，每次 start 都补。
    g_renderer_still.load()->setYuvMatrix(g_yuv_matrix.load());
    // v0.12.70：测光接管 + 高光优先的焦点偏置也走快照（后建实例默认 false/-1）
    g_renderer_still.load()->setMeterManual(g_meter_manual.load());
    g_renderer_still.load()->setMeterFocusPoint(g_meter_focus_x.load(),
                                                g_meter_focus_y.load());
    Logger::instance().log(
        LogLevel::kInfo, "engine", "engine.still_start",
        std::string("{\"fresh\":true,\"eglLow\":") +
            (stillEgl().lowPriorityContext() ? "1" : "0") + ",\"eglPriExt\":" +
            (stillEgl().contextPriorityExt() ? "1" : "0") +
            ",\"eglRequested\":" + std::to_string(stillEgl().requestedPriority()) +
            ",\"eglActual\":" + std::to_string(stillEgl().actualPriority()) + "}");
  } else {
    Logger::instance().log(
        LogLevel::kInfo, "engine", "engine.still_start",
        std::string("{\"fresh\":false,\"eglLow\":") +
            (stillEgl().lowPriorityContext() ? "1" : "0") + ",\"eglPriExt\":" +
            (stillEgl().contextPriorityExt() ? "1" : "0") +
            ",\"eglRequested\":" + std::to_string(stillEgl().requestedPriority()) +
            ",\"eglActual\":" + std::to_string(stillEgl().actualPriority()) + "}");
  }
  return JNI_TRUE;
}

// 0.13.21：预热（见 FrameRenderer::warmup）。调用前必须已 nativeStillStart 成功；
// 在本线程（still 线程）执行，所有分配与后续拍照共用同一 context。
extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeStillWarmup(JNIEnv*, jobject, jint w,
                                                    jint h, jint rot, jboolean pc3d,
                                                    jboolean prefilter, jint spectralMask) {
  FrameRenderer* r = g_renderer_still.load();
  if (r == nullptr) return JNI_FALSE;
  if (g_still_surface == EGL_NO_SURFACE ||
      !stillEgl().makeCurrent(g_still_surface))
    return JNI_FALSE;
  const FrameRenderer::SpectralWarmupPath path{
      (spectralMask & 1) != 0, (spectralMask & 2) != 0, (spectralMask & 4) != 0};
  return r->warmup(static_cast<int>(w), static_cast<int>(h),
                   static_cast<int>(rot), pc3d == JNI_TRUE, prefilter == JNI_TRUE,
                   spectralMask >= 0 ? &path : nullptr)
             ? JNI_TRUE
             : JNI_FALSE;
}

// 空闲释放（v0.10.88）：合成链在全分辨率下会留下约 2GB 中间纹理（RCD 三段 +
// DFT + 高光重建的 RGBA16F 全分辨率 target），实测拍完常驻 2418MB 不回落
// （对照：单实例路径拍完回到 459MB）。这里在**空闲一段时间后**把拍照实例整体
// 销毁、下次拍照再重建：
//   - context / pbuffer **保留**（只销毁 FrameRenderer，省掉 EGL 重建）
//   - 所有 GL 调用都排在同一条 Handler 队列上串行，销毁必然排在在飞合成之后
//     —— 不存在 v0.10.83 那个"新线程复用旧实例"的竞态
//   - 重建 ~60ms（实测 initMs 50~117ms，Mali shader 缓存命中），首张可接受
// 与 nativeStillStart 的幂等约定配套：置空后下一次 start 会重新 new + init，
// 并由 start 里的 applyLutSnapshot 补齐风格层。
//
// v0.10.89 修正：**context 也一起销毁**。真机实测（0.10.88 日志）发现只销毁
// FrameRenderer 时，重建后的首次合成会在 `ensureRawTex` 的 glTexImage2D
// （4080×3072 R16UI，25MB）上失败（`raw.upload_failed`），进而回退预览线程、
// 造成 3.4s 停更——同一个 context 内反复创建/销毁大批全分辨率纹理后，Mali 的
// 分配状态不干净。整条销毁掉、下次 init 重建，则与"首次启动"完全同构
//（实测首次 initMs 59ms，重建 67ms，代价相同）。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeStillDestroy(JNIEnv*, jobject) {
  FrameRenderer* r = g_renderer_still.load();
  if (r != nullptr) {
    if (stillEgl().makeCurrent(g_still_surface)) r->release();
    delete r;
    g_renderer_still.store(nullptr);
  }
  if (g_still_surface != EGL_NO_SURFACE) {
    stillEgl().destroySurface(g_still_surface);
    g_still_surface = EGL_NO_SURFACE;
  }
  stillEgl().makeCurrent(EGL_NO_SURFACE);
  stillEgl().release();  // 连 context 一起销毁（display 常驻，下次 init 重建）
  Logger::instance().log(LogLevel::kInfo, "engine", "engine.still_destroy", "{}");
}

extern "C" JNIEXPORT jint JNICALL
Java_com_filmkit_app_EngineBridge_nativeCreateOesTexture(JNIEnv*, jobject) {
  if (!g_renderer) return 0;
  glGenTextures(1, &g_oes_tex);
  glBindTexture(GL_TEXTURE_EXTERNAL_OES, g_oes_tex);
  glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
  glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
  glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
  glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
  g_renderer->setOesTexture(g_oes_tex);
  Logger::instance().log(LogLevel::kInfo, "engine", "oes.created",
                         "{\"id\":" + std::to_string(g_oes_tex) + "}");
  return static_cast<jint>(g_oes_tex);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineSubmitST(
    JNIEnv* env, jobject, jfloatArray st, jint src_w, jint src_h, jint rotation,
    jdoubleArray film, jboolean fill_test) {
  if (!g_renderer || !g_window) return JNI_FALSE;
  (void)src_w;
  (void)src_h;

  float m[16] = {0};
  if (st) env->GetFloatArrayRegion(st, 0, 16, m);
  const FilmParams p = paramsFromJava(env, film);

  const int dst_w = ANativeWindow_getWidth(g_window);
  const int dst_h = ANativeWindow_getHeight(g_window);

  // 预览 center-crop：按（旋转换轴后的）源宽高比适配目标视口——铺满、不拉伸。
  // v0.3.5 的旧问题在于用未换轴的名义尺寸算错裁剪方向（横竖轴颠倒 → 双重裁剪）；
  // uScale 是绕中心采样窗：sx/sy 分别为 u/v 轴采样比例，按 rot 奇偶与源/目标
  // 宽高比关系选取缩轴，保证显示内容比例 = 视口比例。
  float sx = 1.0f, sy = 1.0f;
  if (src_w > 0 && src_h > 0 && dst_h > 0) {
    // 四象限组合（v0.5.4 教训：sx/sy 分配依赖着色器自转奇偶，不能只看净旋转）：
    //   even+无ST换轴: 显示比例 = sx*W/(sy*H)   odd+无ST换轴: 显示比例 = sy*H/(sx*W)
    //   even+ST换轴:   显示比例 = sx*H/(sy*W)   odd+ST换轴:   显示比例 = sy*W/(sx*H)
    // srcAspect 取换轴后的源宽高比；sx/sy 谁缩由 shaderSwap 决定，与已知正确的
    // v0.5.2 状态（even+stSwap → 全 1）自洽。
    const bool stSwap = m[4] > 0.5f || m[4] < -0.5f;
    const bool shaderSwap = (rotation % 2) != 0;
    const bool swapped = stSwap != shaderSwap;
    const float srcAspect =
        swapped ? (float)src_h / (float)src_w : (float)src_w / (float)src_h;
    const float a = (float)dst_w / (float)dst_h;
    if (!shaderSwap) {
      sx = (a / srcAspect < 1.0f) ? a / srcAspect : 1.0f;
      sy = (srcAspect / a < 1.0f) ? srcAspect / a : 1.0f;
    } else {
      sx = (srcAspect / a < 1.0f) ? srcAspect / a : 1.0f;
      sy = (a / srcAspect < 1.0f) ? a / srcAspect : 1.0f;
    }
  }

  const auto draw_start = std::chrono::steady_clock::now();
  const bool ok = g_renderer->submitFrame(m, rotation, sx, sy, dst_w, dst_h, p,
                                          fill_test == JNI_TRUE);
  if (!ok) return JNI_FALSE;

  const auto draw_done = std::chrono::steady_clock::now();
  if (!engineEgl().swapBuffers(g_win_surface)) {
    Logger::instance().log(LogLevel::kError, "engine", "render.swap_failed",
                           "{\"frames\":" +
                               std::to_string(g_renderer->frameCount()) + "}");
    return JNI_FALSE;
  }
  const auto swap_done = std::chrono::steady_clock::now();
  const double draw_ms = std::chrono::duration<double, std::milli>(draw_done - draw_start).count();
  const double swap_ms = std::chrono::duration<double, std::milli>(swap_done - draw_done).count();
  if (FrameRenderer::previewScale() < 1.f && draw_ms + swap_ms >= 40.) {
    Logger::instance().log(LogLevel::kInfo, "engine", "preview.slow_submit",
        "{\"drawMs\":" + std::to_string(draw_ms) +
        ",\"swapMs\":" + std::to_string(swap_ms) + "}");
  }
  static int64_t last_logged = 0;
  const int64_t f = g_renderer->frameCount();
  if (f == 1 || f - last_logged >= 120) {
    last_logged = f;
    char rs[16];
    std::snprintf(rs, sizeof(rs), "%.2f", FrameRenderer::previewScale());
    Logger::instance().log(
        LogLevel::kInfo, "engine", "preview.frame",
        "{\"frames\":" + std::to_string(f) +
            ",\"dstW\":" + std::to_string(dst_w) +
            ",\"dstH\":" + std::to_string(dst_h) + ",\"rs\":" + rs + "}");
  }
  return JNI_TRUE;
}

// 静拍 YUV 解码矩阵：0 = BT.601（默认），1 = BT.709
// v0.10.85（审查 R4）：设置页在**主线程**调本函数，而 g_renderer 由预览线程
// 创建/delete —— 直接写 g_renderer->yuv_matrix_（无锁内联）是既存的 UAF 崩溃点。
// 现在只写进程级快照，实际下发在 nativeEngineStart（预览线程）。代价：切换开关
// 需下次进入相机生效（设置页文案已注明）。
// 注：YUV 单帧静拍路径仍在预览渲染线程上（未迁移到拍照侧实例），所以只作用于
// g_renderer；将来迁移这条路径时要一并同步到 g_renderer_still。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineSetYuvMatrix(JNIEnv* env, jobject,
                                                           jint m) {
  (void)env;
  g_yuv_matrix.store(m);
}

// 预览降载（v0.10.93）：拍照期间把预览链中间渲染缩到 s×。任意线程可调——
// 写方是进程级 atomic（FrameRenderer.cpp 的 g_preview_scale），渲染线程每帧
// submitFrame 开头 load，下一帧生效；不需要排队到渲染线程，也没有与
// nativeEngineStop 的生命周期竞态。成片链不经 submitFrame，画质不受影响。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineSetPreviewScale(JNIEnv*, jobject,
                                                              jfloat scale) {
  FrameRenderer::setPreviewScale(scale);
}

// 诊断统计开关（v0.10.166）：prefs `diag_stats`（**默认开**）= 成片链 5 个阶段
// （D3-camrgb/D4-scene/HR-filmsrc/FILM-out/D5-out-u8）的色度统计量在 **GPU 内归约**
// 后只读回 64 字节，逐阶段写一条 `diag.stats`。上一版的图像 dump（挂 FBO 读浮点图
// → PFM）真机读回失败且破坏渲染状态（成片全黑），已整体删除。
// 只置一个进程级 atomic；关闭时全链零额外开销。任意线程可调。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineSetDiagStats(JNIEnv*, jobject,
                                                           jboolean on) {
  FrameRenderer::setDiagStats(on == JNI_TRUE);
}

// 0.12.258：重读回类诊断开关（prefs `sky_diag`，默认关）。开 = 每张成片额外读回
// 顶部 20% 天空剖面（skyD4/skyFm/skyOut）与 4 条亮度剖面（d4Y/fmY），约 200 次
// 逐行 glReadPixels；关 = 全链零额外读回。闭环护栏的 skyP99 不走这个开关。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineSetSkyDiag(JNIEnv*, jobject,
                                                         jboolean on) {
  FrameRenderer::setSkyDiag(on == JNI_TRUE);
}

// M4：3D LUT（display 域）。data = RGB 交错（.cube 顺序，红最快），长度 size³×3；
// size ≤ 1 或 data 为空 = 关闭。任意线程可调（引擎内部暂存，渲染线程上传纹理）。
// v0.10.85：同时写入进程级快照并下发到预览 / 拍照两个实例 —— 拍照侧实例可能
// 还没建（懒创建），快照保证它建起来时立刻补齐风格层。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineSetLut(JNIEnv* env, jobject, jint size,
                                                     jfloatArray data,
                                                     jfloatArray domain_min,
                                                     jfloatArray domain_max) {
  if (data == nullptr || size <= 1) {
    {
      std::lock_guard<std::mutex> lk(g_lut_mu);
      g_lut_data.clear();
      g_lut_size = 0;
    }
    applyLutSnapshot(g_renderer);
    applyLutSnapshot(g_renderer_still.load());
    return;
  }
  const jsize want = static_cast<jsize>(size) * size * size * 3;
  if (env->GetArrayLength(data) < want) {
    // 契约不符：宁可不生效也不越界读（真机日志可由 lut.load 缺项反查）
    return;
  }
  std::vector<float> buf(static_cast<size_t>(want));
  env->GetFloatArrayRegion(data, 0, want, buf.data());
  float dmin[3] = {0.0f, 0.0f, 0.0f};
  float dmax[3] = {1.0f, 1.0f, 1.0f};
  if (domain_min != nullptr && env->GetArrayLength(domain_min) >= 3) {
    env->GetFloatArrayRegion(domain_min, 0, 3, dmin);
  }
  if (domain_max != nullptr && env->GetArrayLength(domain_max) >= 3) {
    env->GetFloatArrayRegion(domain_max, 0, 3, dmax);
  }
  {
    std::lock_guard<std::mutex> lk(g_lut_mu);
    g_lut_data = buf;
    g_lut_size = size;
    for (int i = 0; i < 3; ++i) {
      g_lut_dmin[i] = dmin[i];
      g_lut_dmax[i] = dmax[i];
    }
  }
  applyLutSnapshot(g_renderer);
  applyLutSnapshot(g_renderer_still.load());
}

// 静拍：全分辨率 YUV → CPU 转 RGB → 胶片链 → 读回 RGBA（旋转后尺寸）
// use_still（v0.10.93）：走拍照侧实例 —— 单帧路径迁出预览线程，亮光下拍一张
// 不再把预览渲染线程占住 ~1s（实测单帧 RCD passMs 766ms → 预览 gap 1038ms、
// fps 掉到 2）。路由语义与 nativeEngineSubmitRawBurst 完全一致。
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineSubmitStill(
    JNIEnv* env, jobject, jobject y_buf, jobject u_buf, jobject v_buf, jint w,
    jint h, jint y_stride, jint uv_stride, jint uv_pix, jint rotation,
    jdoubleArray film, jboolean use_still, jboolean ten_bit) {
  FrameRenderer* r = g_renderer;
  if (use_still == JNI_TRUE) {
    if (g_renderer_still.load() == nullptr) {
      Logger::instance().log(LogLevel::kError, "engine", "engine.still_missing",
                             "{}");
      return nullptr;
    }
    if (!stillEgl().makeCurrent(g_still_surface)) return nullptr;
    r = g_renderer_still.load();
  }
  if (!r) return nullptr;
  t_last_submit = r;   // 供本线程的 gainmap 读回定位实例
  const FilmParams p = paramsFromJava(env, film);
  std::vector<uint8_t> rgba;
  const int64_t t0 = nowMs();
  const bool ok = r->submitStill(
      env->GetDirectBufferAddress(y_buf), env->GetDirectBufferAddress(u_buf),
      v_buf ? env->GetDirectBufferAddress(v_buf) : nullptr, w, h, y_stride,
      uv_stride, uv_pix, rotation, p, &rgba, ten_bit == JNI_TRUE);
  Logger::instance().log(
      LogLevel::kInfo, "camera", "render.single_done",
      "{\"kind\":\"yuv\",\"path\":\"" +
          std::string(use_still == JNI_TRUE ? "still" : "preview") +
          "\",\"bits\":" + (ten_bit == JNI_TRUE ? "10" : "8") +
          ",\"ms\":" + std::to_string(nowMs() - t0) +
          ",\"ok\":" + (ok ? "true" : "false") +
          ",\"bytes\":" + std::to_string(rgba.size()) + "}");
  if (!ok) return nullptr;
  return rgbaToJavaArray(env, rgba);
}

// 编辑器通路（E1-3，2026-10-08）：已保存的成片 JPEG（RGBA8，**显示域 sRGB，已过
// OETF**，顶行在前）→ 只重跑 OETF 之后的三段（3D LUT → 颗粒 → TPDF dither）→ RGBA8。
// ⚠ 绝不路由到 nativeEngineSubmitStill：后者在 pass1 后调 passFilm ⇒ 对已成片的图
//   再跑一遍 filmic + 域比归一（双重影调映射，画面显著变暗变灰，可行性报告 R1）。
// 走预览侧实例 g_renderer（与 nativeEngineSubmitST/Histogram 同实例）；必须在
// **有 current EGL context 的渲染线程**上调用。
//
// E2-12 裁剪（ADR-16；几何变换，**不进 FilmParams**）：
//   out_w/out_h —— **输出**尺寸（Kotlin 侧按裁剪矩形的像素尺寸 + 旋转交换算好；
//                  不裁剪时 == w/h）。w/h 始终 = 输入位图尺寸。
//   crop_uv     —— 长度 ≥4 的 float[] {x0, y0, cw, ch}（**原图**归一化 UV 子矩形，
//                  原点左上、y 与 Bitmap 行序同向）；nullptr / 长度不足 = 全幅。
//   crop_rot    —— 顺时针 90° 步进（0..3），作用于裁剪后的画面。
// ⚠ 参数顺序必须与 Kotlin 声明/调用**逐位一致**（JNI 按位置解析；见下面
//   nativeEngineSubmitRaw 的注释：曾因顺序错位导致整帧参数全错、成片全黑）。
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineSubmitDisplay(
    JNIEnv* env, jobject, jobject rgba_buf, jint w, jint h, jint out_w,
    jint out_h, jfloatArray crop_uv, jint crop_rot, jdoubleArray film) {
  FrameRenderer* r = g_renderer;
  if (!r) return nullptr;
  t_last_submit = r;   // 供本线程的 gainmap 读回定位实例
  const FilmParams p = paramsFromJava(env, film);
  float crop[4] = {0.0f, 0.0f, 1.0f, 1.0f};
  const float* crop_p = nullptr;  // nullptr = 全幅（引擎内 origin=(0,0) size=(1,1)）
  if (crop_uv != nullptr && env->GetArrayLength(crop_uv) >= 4) {
    env->GetFloatArrayRegion(crop_uv, 0, 4, crop);
    crop_p = crop;
  }
  std::vector<uint8_t> rgba;
  const int64_t t0 = nowMs();
  const bool ok = r->submitDisplay(env->GetDirectBufferAddress(rgba_buf), w, h,
                                   out_w, out_h, crop_p, crop_rot, p, &rgba);
  // 耗时/成败由调用侧记一条；生效性与下发参数值由引擎侧 render.style 记（诊断三件套）
  Logger::instance().log(
      LogLevel::kInfo, "camera", "render.display_done",
      "{\"kind\":\"rgba8\",\"ms\":" + std::to_string(nowMs() - t0) +
          ",\"ok\":" + (ok ? "true" : "false") +
          ",\"inW\":" + std::to_string(w) + ",\"inH\":" + std::to_string(h) +
          ",\"outW\":" + std::to_string(out_w) +
          ",\"outH\":" + std::to_string(out_h) +
          ",\"cropRot\":" + std::to_string(crop_rot) +
          ",\"bytes\":" + std::to_string(rgba.size()) + "}");
  if (!ok) return nullptr;
  return rgbaToJavaArray(env, rgba);
}

// 静拍 RAW（M2-3）：u16 Bayer → 黑阶/WB/demosaic/CCM（GPU）→ 胶片链 → RGBA
// demosaic：0=bilinear（速度档）1=RCD 三段管线（质量档，M3-1）
// noise_strength：降噪强度 0-2（C 专项滑杆：0=关 1=真实 σ 2=2×σ，仅 RCD 生效）
// noise_model：6 float [S_r,S_g,S_b,O_r,O_g,O_b]（C 专项，[0,1] 归一化 raw 域）；
//              null/长度不足 = 无效 → 走 noise_sigma legacy 回退
// noise_sigma：归一化域噪声 σ（legacy 回退；≤0 时引擎内估计）
// lsc/lsc_cols/lsc_rows：镜头阴影增益网格（RGB 交错，null = 关闭/无数据 → 恒等）
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineSubmitRaw(
    JNIEnv* env, jobject, jobject raw_buf, jint w, jint h, jint row_stride_px,
    jint cfa, jfloatArray black_phase, jint white_level, jfloat neutral_r,
    jfloat neutral_g, jfloat neutral_b, jfloatArray ccm, jfloatArray lsc,
    jint lsc_cols, jint lsc_rows, jint rotation, jint demosaic,
    jfloat noise_strength, jfloatArray noise_model, jfloat noise_sigma,
    // ⚠ 顺序必须与 Kotlin 声明/调用一致（nnDn, film, useStill）——
    // 曾错写成 (film, use_still, nn_dn)：JNI 按位置解析 ⇒ Kotlin 传的 useStill=true
    // 落到 nn_dn 上（NN"已判死恒关"却真跑），film 数组落到 use_still（jboolean）、
    // nnDn=false 落到 film ⇒ FilmParams 解析到垃圾 ⇒ **整帧参数全错、成片全黑**。
    // 该路径只在"多帧融合=关"时走到，故长期未被发现（2026-10-05 用户实测暴露）。
    jboolean nn_dn, jdoubleArray film, jboolean use_still, jboolean ten_bit,
    jbyteArray spectral_profile, jbyteArray spectral_response, jdoubleArray spectral_options) {
  // NN 回桥（v0.10.102）：注入推理/信息回调 + 刷新 env 快照（契约见 g_nn 注释）
  g_nn.env = env;
  FrameRenderer::setNnInferFn(&nnBridgeInfer);
  FrameRenderer::setNnInfoFn(&nnBridgeInfo);
  // v0.10.93：单帧 RAW 与 MFNR burst 同构的拍照侧实例路由（use_still），单帧
  // 合成（passMs 610~766ms）不再占住预览渲染线程。调用线程已在 nativeStillStart
  // makeCurrent，这里再确认一次（幂等）。
  FrameRenderer* r = g_renderer;
  if (use_still == JNI_TRUE) {
    if (g_renderer_still.load() == nullptr) {
      Logger::instance().log(LogLevel::kError, "engine", "engine.still_missing",
                             "{}");
      return nullptr;
    }
    if (!stillEgl().makeCurrent(g_still_surface)) return nullptr;
    r = g_renderer_still.load();
  }
  if (!r || !raw_buf) return nullptr;
  t_last_submit = r;
  float black4[4] = {0, 0, 0, 0};
  if (black_phase) {
    const jsize bn = env->GetArrayLength(black_phase);
    if (bn >= 4) env->GetFloatArrayRegion(black_phase, 0, 4, black4);
  }
  float ccm9[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
  if (ccm) {
    const jsize cn = env->GetArrayLength(ccm);
    if (cn >= 9) env->GetFloatArrayRegion(ccm, 0, 9, ccm9);
  }
  // C 专项：噪声模型（6 float；长度不足 = 无效，防呆）
  float model6[6] = {0, 0, 0, 0, 0, 0};
  bool model_ok = false;
  if (noise_model != nullptr && env->GetArrayLength(noise_model) >= 6) {
    env->GetFloatArrayRegion(noise_model, 0, 6, model6);
    model_ok = true;
  }
  // LSC 网格：长度不足视为无数据（防呆，避免越界读）
  std::vector<float> lsc_buf;
  const float* lsc_ptr = nullptr;
  if (lsc != nullptr && lsc_cols > 1 && lsc_rows > 1) {
    const jsize want = static_cast<jsize>(lsc_cols) * lsc_rows * 3;
    if (env->GetArrayLength(lsc) >= want) {
      lsc_buf.resize(static_cast<size_t>(want));
      env->GetFloatArrayRegion(lsc, 0, want, lsc_buf.data());
      lsc_ptr = lsc_buf.data();
    }
  }
  const FilmParams p = paramsFromJava(env, film);
  std::vector<uint8_t> rgba;
  const int64_t t0 = nowMs();
  if (!prepareSpectralCapture(env, r, p, spectral_profile, spectral_response, spectral_options)) return nullptr;
  const bool ok = r->submitRaw(
      env->GetDirectBufferAddress(raw_buf), w, h, row_stride_px, cfa, black4,
      white_level, neutral_r, neutral_g, neutral_b, ccm ? ccm9 : nullptr,
      lsc_ptr, lsc_cols, lsc_rows, rotation, p, demosaic, noise_strength,
      model_ok ? model6 : nullptr, noise_sigma, nn_dn == JNI_TRUE, &rgba,
      ten_bit == JNI_TRUE);
  Logger::instance().log(
      LogLevel::kInfo, "camera", "render.single_done",
      "{\"kind\":\"raw\",\"path\":\"" +
          std::string(use_still == JNI_TRUE ? "still" : "preview") +
          "\",\"bits\":" + (ten_bit == JNI_TRUE ? "10" : "8") +
          ",\"ms\":" + std::to_string(nowMs() - t0) +
          ",\"ok\":" + (ok ? "true" : "false") +
          ",\"bytes\":" + std::to_string(rgba.size()) + "}");
  if (!ok) return nullptr;
  return rgbaToJavaArray(env, rgba);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativePresentRawPreview(
    JNIEnv* env, jobject, jobject raw, jint w, jint h, jint stride,
    jint cfa, jfloatArray black, jint white, jfloatArray neutral, jfloatArray ccm,
    jfloatArray lsc, jint lsc_cols, jint lsc_rows, jint rotation, jfloat zoom, jboolean mirror,
    jdoubleArray film, jbyteArray profile, jbyteArray response, jdoubleArray options) {
  if (!g_renderer || !g_window || !raw || w < 2 || h < 2 || stride < w ||
      !black || env->GetArrayLength(black) != 4 ||
      !neutral || env->GetArrayLength(neutral) != 3 ||
      (ccm && env->GetArrayLength(ccm) != 9)) return JNI_FALSE;
  const int64_t bytes = 2 * (static_cast<int64_t>(h - 1) * stride + w);
  const void* pixels = env->GetDirectBufferAddress(raw);
  if (!pixels || env->GetDirectBufferCapacity(raw) < bytes) return JNI_FALSE;
  float black4[4], neutral3[3], ccm9[9];
  env->GetFloatArrayRegion(black, 0, 4, black4);
  env->GetFloatArrayRegion(neutral, 0, 3, neutral3);
  if (ccm) env->GetFloatArrayRegion(ccm, 0, 9, ccm9);
  std::vector<float> shading;
  if (lsc && lsc_cols > 1 && lsc_rows > 1 && lsc_cols <= 64 && lsc_rows <= 64) {
    const int n = 3 * lsc_cols * lsc_rows;
    if (env->GetArrayLength(lsc) == n) {
      shading.resize(n);
      env->GetFloatArrayRegion(lsc, 0, n, shading.data());
    }
  }
  const auto p = paramsFromJava(env, film);
  if (env->ExceptionCheck() ||
      (std::lround(p.engine_slot) != filmkit::kSpektrafilmSlot && std::lround(p.engine_slot) != filmkit::kDigitalSlot) ||
      !prepareSpectralCapture(env, g_renderer, p, profile, response, options, true)) return JNI_FALSE;
  const bool drawn = g_renderer->drawSpectralViewfinder(
      pixels, w, h, stride, cfa, black4, white, neutral3, ccm ? ccm9 : nullptr,
      shading.empty() ? nullptr : shading.data(), lsc_cols, lsc_rows, p,
      ANativeWindow_getWidth(g_window), ANativeWindow_getHeight(g_window),
      rotation, zoom, mirror == JNI_TRUE);
  return drawn && engineEgl().swapBuffers(g_win_surface) ? JNI_TRUE : JNI_FALSE;
}

// 多帧融合（MFNR 阶段一，v0.9.0）：count 帧 u16 Bayer → Bayer 域对齐 + 加权
// 均值（引擎内）→ 与 nativeEngineSubmitRaw 相同的成片链。
// frames[i] = 第 i 帧的 direct ByteBuffer（Image plane[0]，参考帧 = frames[0]）；
// row_strides_px[i] = 像素单位行距；其余元数据语义同 nativeEngineSubmitRaw，
// 统一取帧 0（burst 恒曝光）。
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineSubmitRawBurst(
    JNIEnv* env, jobject, jobjectArray frames, jint count,
    jintArray row_strides_px, jint w, jint h, jint cfa, jfloatArray black_phase,
    jint white_level, jfloat neutral_r, jfloat neutral_g, jfloat neutral_b,
    jfloatArray ccm, jfloatArray lsc, jint lsc_cols, jint lsc_rows,
    jint rotation, jint demosaic, jfloat noise_strength, jfloatArray noise_model,
    jfloat noise_sigma, jfloat ref_noise_scale, jboolean use_dft, jboolean align_l1,
    jboolean align_ab, jboolean p0_sub, jboolean nn_dn, jfloat short_ratio,
    jfloat short_sat, jdoubleArray film, jboolean use_still, jboolean ten_bit,
    jfloatArray hdr_ev, jfloatArray hdr_gain_arr, jint hdr_high_idx,
    jbyteArray spectral_profile, jbyteArray spectral_response, jdoubleArray spectral_options) {
  // NN 回桥（v0.10.102）：注入推理/信息回调 + 刷新 env 快照（契约见 g_nn 注释）
  g_nn.env = env;
  FrameRenderer::setNnInferFn(&nnBridgeInfer);
  FrameRenderer::setNnInfoFn(&nnBridgeInfo);
  // v0.10.85：use_still = 走拍照侧实例（独立线程 + 独立 context），预览线程不再
  // 被这条 1.6~3.4s 的链阻塞。context 是 per-thread current，调用线程已在
  // nativeStillStart 里 makeCurrent；这里再确认一次（幂等）。
  FrameRenderer* r = g_renderer;
  if (use_still == JNI_TRUE) {
    if (g_renderer_still.load() == nullptr) {
      // Kotlin 侧 ensureStarted 成功才会走这条路，走到这里说明生命周期出错：
      // 明确报错而不是偷偷退回预览实例（那个 context 不在本线程上 current）
      Logger::instance().log(LogLevel::kError, "engine", "engine.still_missing",
                             "{}");
      return nullptr;
    }
    if (!stillEgl().makeCurrent(g_still_surface)) return nullptr;
    r = g_renderer_still.load();
  }
  if (!r || !frames || count <= 0) return nullptr;
  t_last_submit = r;   // 供本线程的 nativeReadGainmap 定位实例
  std::vector<const void*> bufs(static_cast<size_t>(count), nullptr);
  for (int i = 0; i < count; ++i) {
    jobject buf = env->GetObjectArrayElement(frames, i);
    if (!buf) return nullptr;
    bufs[static_cast<size_t>(i)] = env->GetDirectBufferAddress(buf);
    env->DeleteLocalRef(buf);
    if (!bufs[static_cast<size_t>(i)]) return nullptr;
  }
  std::vector<int> strides(static_cast<size_t>(count), 0);
  if (env->GetArrayLength(row_strides_px) >= count) {
    env->GetIntArrayRegion(row_strides_px, 0, count, strides.data());
  }
  float black4[4] = {0, 0, 0, 0};
  if (black_phase) {
    const jsize bn = env->GetArrayLength(black_phase);
    if (bn >= 4) env->GetFloatArrayRegion(black_phase, 0, 4, black4);
  }
  float ccm9[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
  if (ccm) {
    const jsize cn = env->GetArrayLength(ccm);
    if (cn >= 9) env->GetFloatArrayRegion(ccm, 0, 9, ccm9);
  }
  // C 专项：噪声模型（6 float；长度不足 = 无效，防呆）
  float model6[6] = {0, 0, 0, 0, 0, 0};
  bool model_ok = false;
  if (noise_model != nullptr && env->GetArrayLength(noise_model) >= 6) {
    env->GetFloatArrayRegion(noise_model, 0, 6, model6);
    model_ok = true;
  }
  std::vector<float> lsc_buf;
  const float* lsc_ptr = nullptr;
  if (lsc != nullptr && lsc_cols > 1 && lsc_rows > 1) {
    const jsize want = static_cast<jsize>(lsc_cols) * lsc_rows * 3;
    if (env->GetArrayLength(lsc) >= want) {
      lsc_buf.resize(static_cast<size_t>(want));
      env->GetFloatArrayRegion(lsc, 0, want, lsc_buf.data());
      lsc_ptr = lsc_buf.data();
    }
  }
  const FilmParams p = paramsFromJava(env, film);
  // HDR 融合 P3（0.12.82）：每帧实测 EV 偏移（相对帧 0，count 个；null/长度不足
  // = 关闭，链路 = 旧 bracket 行为）。frame_scale[i] = 2^(−ev[i]) 引擎内派生。
  float hdr_ev4[4] = {0, 0, 0, 0};
  const float* hdr_ev_ptr = nullptr;
  if (hdr_ev != nullptr && env->GetArrayLength(hdr_ev) >= count && count <= 4) {
    env->GetFloatArrayRegion(hdr_ev, 0, count, hdr_ev4);
    hdr_ev_ptr = hdr_ev4;
  }
  // HDR 融合 P3（0.12.83）：每帧/zero 的 ISO 增益比（DFT/mismatch 读噪声项
  // B×(gr·s)²；null = 全 1）。旧 bracket 路径不传（零回归）。
  float hdr_gain4[4] = {1, 1, 1, 1};
  const float* hdr_gain_ptr = nullptr;
  if (hdr_gain_arr != nullptr && env->GetArrayLength(hdr_gain_arr) >= count &&
      count <= 4) {
    env->GetFloatArrayRegion(hdr_gain_arr, 0, count, hdr_gain4);
    hdr_gain_ptr = hdr_gain4;
  }
  std::vector<uint8_t> rgba;
  const int64_t t0 = nowMs();
  if (!prepareSpectralCapture(env, r, p, spectral_profile, spectral_response, spectral_options)) return nullptr;
  const bool ok = r->submitRawBurst(
      bufs.data(), count, strides.data(), w, h, cfa, black4, white_level,
      neutral_r, neutral_g, neutral_b, ccm ? ccm9 : nullptr, lsc_ptr, lsc_cols,
      lsc_rows, rotation, p, demosaic, noise_strength,
      model_ok ? model6 : nullptr, noise_sigma, ref_noise_scale,
      use_dft == JNI_TRUE, align_l1 == JNI_TRUE, align_ab == JNI_TRUE,
      p0_sub == JNI_TRUE, nn_dn == JNI_TRUE, short_ratio, short_sat,
      hdr_ev_ptr, hdr_gain_ptr, hdr_high_idx, &rgba, ten_bit == JNI_TRUE);
  // 每次 burst 落一条路径/耗时/结果记录（v0.10.85 审查 P2）：raw.render 不区分实例，
  // 靠这条把"哪条路、第几张、多久、成没成"钉住；失败也必须留痕。
  Logger::instance().log(
      LogLevel::kInfo, "camera", "render.burst_done",
      "{\"seq\":" + std::to_string(g_burst_seq.fetch_add(1) + 1) +
          ",\"path\":\"" + (use_still == JNI_TRUE ? "still" : "preview") +
          "\",\"bits\":" + (ten_bit == JNI_TRUE ? "10" : "8") +
          ",\"ms\":" + std::to_string(nowMs() - t0) +
          ",\"ok\":" + (ok ? "true" : "false") +
          ",\"bytes\":" + std::to_string(rgba.size()) + "}");
  if (!ok) return nullptr;
  return rgbaToJavaArray(env, rgba);
}

// 预览实时直方图（M3）：out 长度 ≥2（建议 256），填充显示域亮度分布；
// 返回 false = 还没有可用的预览帧（纹理未就绪）
extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineHistogram(JNIEnv* env, jobject,
                                                        jintArray out) {
  if (!g_renderer || !out) return JNI_FALSE;
  const jsize n = env->GetArrayLength(out);
  if (n < 2) return JNI_FALSE;
  std::vector<int> h(static_cast<size_t>(n), 0);
  if (!g_renderer->histogram(h.data(), n)) return JNI_FALSE;
  env->SetIntArrayRegion(out, 0, n, h.data());
  return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_filmkit_app_EngineBridge_nativeEngineGetStats(JNIEnv* env, jobject) {
  const int64_t frames = g_renderer ? g_renderer->frameCount() : 0;
  const int w = g_renderer ? g_renderer->sceneW() : 0;
  const int h = g_renderer ? g_renderer->sceneH() : 0;
  // 曝光决策专项 v2（2026-10-02）：带出高光保护判据 —— w99/w999/wmax 是**EV 之前**的
  // 场景高光分位（log2 相对中灰），camera 侧据此决定静拍是否为了留高光余量而欠曝。
  // clipB = 成片高光重建命中块数（核对欠曝效果）。std::to_string 不截断，JSON 合法。
  // 注意：std::to_string(NaN) = "nan" 是**非法 JSON**（本项目被非法 JSON 吞过整行
  // 日志），故先过 finite 闸 —— 未出帧时这些量本就是 0，语义等价。
  const auto jf = [](float v) {
    return std::isfinite(v) ? std::to_string(v) : std::string("0.0");
  };
  // v0.11.59：成片统计在**独立实例** g_renderer_still 上（拍照线程，prefs still_thread），
  // 用 g_renderer 读会恒 0（同 2026-10-20 nativeReadGainmap 用错实例的坑）。
  FrameRenderer* sr = g_renderer_still.load();
  if (sr == nullptr) sr = g_renderer;
  return toJString(env, "{\"frames\":" + std::to_string(frames) +
                            ",\"w\":" + std::to_string(w) +
                            ",\"h\":" + std::to_string(h) +
                            ",\"w99\":" + jf(g_renderer ? g_renderer->sceneW99() : 0.0f) +
                            ",\"w999\":" + jf(g_renderer ? g_renderer->sceneW999() : 0.0f) +
                            // 成片链专用（预览域与 RAW 域不是一个尺度，见 stillW999 注释）
                            ",\"sw999\":" + jf(sr ? sr->stillW999() : 0.0f) +
                            // 当帧预览链的 P99.9（已 ÷ 域比回 RAW 等效域）—— 采集端
                            // 高光保护用**当帧**信息，不跨张（v0.12.247）
                            // ⚠ 2026-11-13：必须读**预览实例** g_renderer。`last_pv_w999_raw_`
                            // 只在预览帧（still=false）上写，而 g_renderer_still 只做拍照、
                            // 从不着预览帧 ⇒ 读 sr 会恒 0；sr 为空时 fallback 到 g_renderer
                            // 又有值 ⇒ still 引擎"建/不建"交替时统计在 0 与有效值之间跳，
                            // 表现为**隔张差 3~4EV**（真机 13:57:01 hlEv=-99 vs 13:57:27
                            // hlEv=4.948，同场景连拍）。这是"用错实例"的第三次复发。
                            ",\"pw999\":" + jf(g_renderer ? g_renderer->previewW999Raw() : 0.0f) +
                            // 2026-11-13 诊断：这份统计"谁写了、谁没写"，一次拍摄就能分辨
                            // 是预览链没跑 measureSceneStats，还是又读错了实例。
                            ",\"pw999sr\":" + jf(sr ? sr->previewW999Raw() : 0.0f) +
                            ",\"hasSr\":" + std::to_string(g_renderer_still.load() != nullptr ? 1 : 0) +
                            ",\"hasPv\":" + std::to_string(g_renderer != nullptr ? 1 : 0) +
                            ",\"p999pv\":" + jf(g_renderer ? g_renderer->previewP999Raw() : 0.0f) +
                            ",\"dom\":" + jf(g_renderer ? g_renderer->domainRatio() : 0.0f) +
                            ",\"wmax\":" + jf(g_renderer ? g_renderer->sceneWMax() : 0.0f) +
                            ",\"clipB\":" + std::to_string(g_renderer ? g_renderer->highlightClipBlocks() : -1) + "}");
}

#ifdef FILMKIT_HDR
// ── JPEG/R → 纯 SDR base（v0.11.55）───────────────────────────────────────
// 用户 2026-10-20 定案：HDR 开关本质是**单张图的编辑功能**，核心用途之一是
// **重新导出 SDR 版**（去掉 gainmap 得到普通 JPEG，发给不支持 HDR 的人/微信）。
//
// 为什么走原生提取而不是重编：`Bitmap.compress` 会对 12MP **再压一次 JPEG 有损编码**
//（二次量化），而 JPEG/R 的 base 本来就是一张完整、未经二次压缩的 JPEG —— 直接取出来
// 另存是**零质量损失**。libultrahdr 的 `dec_get_base_image()` 给的就是重封装前的
// 原始 base 字节。
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_filmkit_app_EngineBridge_nativeExtractSdrBase(JNIEnv* env, jclass,
                                                       jbyteArray jpegR) {
  if (!jpegR) return nullptr;
  const jsize n = env->GetArrayLength(jpegR);
  if (n <= 0) return nullptr;
  std::vector<unsigned char> buf(static_cast<size_t>(n));
  env->GetByteArrayRegion(jpegR, 0, n, reinterpret_cast<jbyte*>(buf.data()));
  if (env->ExceptionCheck()) return nullptr;

  uhdr_compressed_image_t in{};
  in.data = buf.data();
  in.data_sz = in.capacity = buf.size();
  in.cg = UHDR_CG_UNSPECIFIED;
  in.ct = UHDR_CT_UNSPECIFIED;
  in.range = UHDR_CR_UNSPECIFIED;

  uhdr_codec_private_t* dec = uhdr_create_decoder();
  if (!dec) return nullptr;
  jbyteArray out = nullptr;
  do {
    if (uhdr_dec_set_image(dec, &in).error_code != UHDR_CODEC_OK) break;
    if (uhdr_dec_probe(dec).error_code != UHDR_CODEC_OK) break;
    const uhdr_mem_block_t* base = uhdr_dec_get_base_image(dec);
    if (!base || !base->data || base->data_sz == 0) break;
    const jsize m = static_cast<jsize>(base->data_sz);
    out = env->NewByteArray(m);
    if (!out) break;
    env->SetByteArrayRegion(out, 0, m, static_cast<const jbyte*>(base->data));
    if (env->ExceptionCheck()) {
      env->DeleteLocalRef(out);
      out = nullptr;
      break;
    }
  } while (false);
  uhdr_release_decoder(dec);
  return out;
}
#endif  // FILMKIT_HDR

// ── gainmap 数学版本切换（v0.11.50，真机 A/B 用）──────────────────────
// 0 = PhotonCamera 版（offset 1e-4）；1 = libultrahdr 官方版（offset 1e-7 + 暗部钳位）。
// 任意线程可调（原子写）；下一次拍照生效。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeSetGainmapMath(JNIEnv*, jclass, jint mode) {
  FrameRenderer::setGainmapMath(static_cast<int>(mode));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_filmkit_app_EngineBridge_nativeGetGainmapMath(JNIEnv*, jclass) {
  return FrameRenderer::gainmapMath();
}

// ── 自动曝光（v0.11.61）──────────────────────────────────────────────────
// 渲染端 EV：本张 RAW 的 P50/P99.9 ⇒ 中灰锚定 + 高光约束（高光优先）。
// 只影响 RAW 静拍链；关 = 与 v0.11.60 逐位一致。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeSetAutoExposure(JNIEnv*, jclass, jboolean on) {
  FrameRenderer::setAutoExposure(on == JNI_TRUE);
}

// 局部影调（tone equalizer）开关：关 = 完全跳过（逐位不变）。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeSetToneEq(JNIEnv*, jclass, jboolean on) {
  FrameRenderer::setToneEq(on == JNI_TRUE);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeGetAutoExposure(JNIEnv*, jclass) {
  return FrameRenderer::autoExposure() ? JNI_TRUE : JNI_FALSE;
}

// v0.12.46 鲁棒测光 A/B（默认关）。开 = 截尾中灰 + 固定目标 0.17；关 = 旧口径。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeSetAeRobust(JNIEnv*, jclass, jboolean on) {
  FrameRenderer::setAeRobust(on == JNI_TRUE);
}

// 0.12.51 显示域 AE 闭环（默认开）。开 = 预览按显示域中位闭环、成片继承同一 EV。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeSetAeDisplay(JNIEnv*, jclass, jboolean on) {
  FrameRenderer::setAeDisplay(on == JNI_TRUE);
}

// 0.12.56 HAL-AE 模式：渲染端 AE 退出，只保留统计。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeSetAeHal(JNIEnv*, jclass, jboolean on) {
  FrameRenderer::setAeHal(on == JNI_TRUE);
}

// 显示域中位（sRGB 编码 0..1，预览 EMA）。Kotlin 外环每 1s 读一次。
extern "C" JNIEXPORT jfloat JNICALL
Java_com_filmkit_app_EngineBridge_nativeGetDisplayP50(JNIEnv*, jclass) {
  return FrameRenderer::displayP50();
}


// ── 预览测光快照（0.12.44）──────────────────────────────────────────────
// 返回 {取景器几何均值 EMA, HAL/RAW 域比}。Kotlin 侧用它算 AE 补偿闭环：
// pvRaw = geo / ratio ⇒ delta = log2(target / pvRaw) ⇒ 累加后下发 HAL。
// 只读进程级全局量（渲染线程写、任意线程读，float 单写单读无需加锁）。
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_filmkit_app_EngineBridge_nativeGetPreviewMetering(JNIEnv* env, jclass) {
  float geo = 0.f, ratio = 0.f;
  FrameRenderer::previewMetering(&geo, &ratio);
  jfloat v[2] = {geo, ratio};
  jfloatArray a = env->NewFloatArray(2);
  if (!a) return nullptr;
  env->SetFloatArrayRegion(a, 0, 2, v);
  return a;
}

// ── HDR gainmap 读回（v0.11.50）─────────────────────────────────────
// 成片链跑完后调用：把 GPU 算好的 1/2 分辨率 8bit gainmap 读回。
// **必须与 nativeEngineSubmitRaw* 在同一个渲染线程**（读的是该线程 EGL 上下文里的纹理）。
// 返回 null = 未生成（HDR 未开启 / 10bit 档 / pass 失败）—— 调用方回退普通 JPEG。
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_filmkit_app_EngineBridge_nativeReadGainmap(JNIEnv* env, jobject) {
  // 用**本线程最后一次 submit 的实例**（拍照走 g_renderer_still，不是 g_renderer）
  FrameRenderer* r = t_last_submit;
  if (!r) return nullptr;
  t_last_submit = r;   // 供本线程的 gainmap 读回定位实例
  std::vector<unsigned char> gm;
  if (!r->readGainmap(&gm) || gm.empty()) return nullptr;
  const jsize n = static_cast<jsize>(gm.size());
  jbyteArray out = env->NewByteArray(n);
  if (!out) return nullptr;
  env->SetByteArrayRegion(out, 0, n, reinterpret_cast<const jbyte*>(gm.data()));
  return out;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_filmkit_app_EngineBridge_nativeGainmapWidth(JNIEnv*, jobject) {
  return t_last_submit ? t_last_submit->gainmapWidth() : 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_filmkit_app_EngineBridge_nativeGainmapHeight(JNIEnv*, jobject) {
  return t_last_submit ? t_last_submit->gainmapHeight() : 0;
}

// ── HDR 能力探测（v0.11.50）──────────────────────────────────────────
// 编译期开关：CMake 的 FILMKIT_HDR=ON 才编进 UltraHdrEncoder.cpp 并 link libultrahdr。
// Kotlin 侧用它区分「本 .so 没带 HDR」与「HDR 真的编码失败」—— 两者都返回 null
// 时，日志里必须能分辨，否则排查方向会错。
extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeHdrAvailable(JNIEnv*, jclass) {
#ifdef FILMKIT_HDR
  return JNI_TRUE;
#else
  return JNI_FALSE;
#endif
}

// ── v0.12.67：测光模式接管（点测 / 高光优先 / 长按 AE-L）───────────────────
// manual=true ⇒ 渲染端 AE 不再补中灰（只留高光约束），成片亮度 = 采集曝光；
// 否则两套 AE 打架：HAL 按用户测光点给光，渲染端又补回统一亮度。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeSetMeterManual(JNIEnv*, jobject, jboolean manual) {
  g_meter_manual.store(manual == JNI_TRUE);
  FrameRenderer* r = g_renderer;
  if (r != nullptr) r->setMeterManual(manual == JNI_TRUE);
  FrameRenderer* rs = g_renderer_still.load();
  if (rs != nullptr && rs != r) rs->setMeterManual(manual == JNI_TRUE);
}

// 高光优先的对焦点偏置（显示归一化坐标；<0 = 无焦点）。
extern "C" JNIEXPORT void JNICALL
Java_com_filmkit_app_EngineBridge_nativeSetMeterFocusPoint(JNIEnv*, jobject, jfloat x,
                                                           jfloat y) {
  g_meter_focus_x.store(x);
  g_meter_focus_y.store(y);
  FrameRenderer* r = g_renderer;
  if (r != nullptr) r->setMeterFocusPoint(x, y);
  FrameRenderer* rs = g_renderer_still.load();
  if (rs != nullptr && rs != r) rs->setMeterFocusPoint(x, y);
}

// 读最近一帧算出的高光簇中心（显示归一化，y 向上）；false = 尚未算出。
extern "C" JNIEXPORT jboolean JNICALL
Java_com_filmkit_app_EngineBridge_nativeGetAeHighlightPoint(JNIEnv* env, jobject,
                                                            jfloatArray out) {
  FrameRenderer* r = g_renderer;
  if (r == nullptr || out == nullptr || env->GetArrayLength(out) < 2) return JNI_FALSE;
  float xy[2] = {0.5f, 0.5f};
  if (!r->getAeHighlightPoint(xy)) return JNI_FALSE;
  env->SetFloatArrayRegion(out, 0, 2, xy);
  return JNI_TRUE;
}
