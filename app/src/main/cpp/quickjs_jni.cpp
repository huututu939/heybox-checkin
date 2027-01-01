#include <jni.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <deque>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#include "quickjs.h"

namespace {

using Clock = std::chrono::steady_clock;

struct HostResult {
    long long id;
    bool ok;
    std::string payload;
};

struct PendingCall {
    JSValue resolve;
    JSValue reject;
};

struct SessionHandle {
    std::atomic<int> refs{1};
    std::atomic<bool> cancel{false};
    std::atomic<bool> closed{false};
    std::mutex state_mutex;
    std::mutex eval_mutex;

    std::mutex queue_mutex;
    std::condition_variable queue_cv;
    std::deque<HostResult> queue;
    long long next_id = 1;
};

void retain_session(SessionHandle* session) {
    if (session != nullptr) session->refs.fetch_add(1, std::memory_order_relaxed);
}

void release_session(SessionHandle* session) {
    if (session == nullptr) return;
    if (session->refs.fetch_sub(1, std::memory_order_acq_rel) == 1) delete session;
}

struct EvalState {
    SessionHandle* session = nullptr;
    Clock::time_point deadline;
    JNIEnv* env = nullptr;
    jobject host = nullptr;
    jmethodID sync_mid = nullptr;
    jmethodID http_mid = nullptr;
    jmethodID timer_mid = nullptr;
    std::unordered_map<long long, PendingCall> pending;
};

bool cancelled_or_expired(EvalState* state) {
    if (state->session->cancel.load(std::memory_order_relaxed)) return true;
    return Clock::now() >= state->deadline;
}

int interrupt_handler(JSContext* ctx, void* opaque) {
    (void)ctx;
    auto* state = static_cast<EvalState*>(opaque);
    return cancelled_or_expired(state) ? 1 : 0;
}

std::string jstring_to_utf8(JNIEnv* env, jstring value) {
    if (value == nullptr) return {};
    const jsize length = env->GetStringLength(value);
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string out;
    out.reserve(static_cast<size_t>(length) * 2);
    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < length) {
            const uint32_t low = chars[i + 1];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (low - 0xDC00);
                ++i;
            }
        }
        if (cp <= 0x7F) {
            out.push_back(static_cast<char>(cp));
        } else if (cp <= 0x7FF) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp <= 0xFFFF) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    env->ReleaseStringChars(value, chars);
    return out;
}

jstring utf8_to_jstring(JNIEnv* env, const std::string& text) {
    std::vector<jchar> out;
    out.reserve(text.size());
    size_t i = 0;
    while (i < text.size()) {
        const unsigned char b0 = static_cast<unsigned char>(text[i]);
        uint32_t cp = 0;
        size_t extra = 0;
        if (b0 < 0x80) {
            cp = b0;
        } else if ((b0 & 0xE0) == 0xC0) {
            cp = b0 & 0x1F;
            extra = 1;
        } else if ((b0 & 0xF0) == 0xE0) {
            cp = b0 & 0x0F;
            extra = 2;
        } else if ((b0 & 0xF8) == 0xF0) {
            cp = b0 & 0x07;
            extra = 3;
        } else {
            cp = 0xFFFD;
        }
        ++i;
        for (size_t k = 0; k < extra && i < text.size(); ++k, ++i) {
            const unsigned char b = static_cast<unsigned char>(text[i]);
            if ((b & 0xC0) != 0x80) {
                cp = 0xFFFD;
                break;
            }
            cp = (cp << 6) | (b & 0x3F);
        }
        if (cp <= 0xFFFF) {
            out.push_back(static_cast<jchar>(cp));
        } else {
            cp -= 0x10000;
            out.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            out.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        }
    }
    return env->NewString(out.data(), static_cast<jsize>(out.size()));
}

jobjectArray make_result(JNIEnv* env, const char* status, const std::string& value) {
    jclass string_class = env->FindClass("java/lang/String");
    if (string_class == nullptr) return nullptr;
    jobjectArray result = env->NewObjectArray(2, string_class, nullptr);
    if (result == nullptr) return nullptr;
    jstring status_str = env->NewStringUTF(status);
    jstring value_str = utf8_to_jstring(env, value);
    env->SetObjectArrayElement(result, 0, status_str);
    env->SetObjectArrayElement(result, 1, value_str);
    env->DeleteLocalRef(status_str);
    env->DeleteLocalRef(value_str);
    return result;
}

std::string js_value_to_utf8(JSContext* ctx, JSValueConst value) {
    const char* raw = JS_ToCString(ctx, value);
    std::string out = raw != nullptr ? raw : "";
    if (raw != nullptr) JS_FreeCString(ctx, raw);
    return out;
}

std::string js_error_to_utf8(JSContext* ctx, JSValueConst value) {
    if (JS_IsObject(value)) {
        JSValue message = JS_GetPropertyStr(ctx, value, "message");
        if (!JS_IsUndefined(message) && !JS_IsException(message)) {
            const std::string text = js_value_to_utf8(ctx, message);
            JS_FreeValue(ctx, message);
            if (!text.empty()) return text;
        } else {
            JS_FreeValue(ctx, message);
        }
    }
    return js_value_to_utf8(ctx, value);
}

JSValue make_js_error(JSContext* ctx, const std::string& message) {
    JSValue error = JS_NewError(ctx);
    if (JS_IsException(error)) return error;
    JS_SetPropertyStr(ctx, error, "message", JS_NewStringLen(ctx, message.data(), message.size()));
    return error;
}

void reject_pending(JSContext* ctx, PendingCall& call, const std::string& message) {
    JSValue error = make_js_error(ctx, message);
    if (JS_IsException(error)) return;
    JSValue ret = JS_Call(ctx, call.reject, JS_UNDEFINED, 1, &error);
    JS_FreeValue(ctx, ret);
    JS_FreeValue(ctx, error);
}

void clear_pending(JSContext* ctx, EvalState* state) {
    for (auto& entry : state->pending) {
        JS_FreeValue(ctx, entry.second.resolve);
        JS_FreeValue(ctx, entry.second.reject);
    }
    state->pending.clear();
}

std::string take_java_exception(JNIEnv* env) {
    jthrowable throwable = env->ExceptionOccurred();
    if (throwable == nullptr) return {};
    env->ExceptionClear();
    std::string message = "Java exception";
    jclass cls = env->GetObjectClass(throwable);
    if (cls != nullptr) {
        jmethodID mid = env->GetMethodID(cls, "toString", "()Ljava/lang/String;");
        if (mid != nullptr) {
            auto text = static_cast<jstring>(env->CallObjectMethod(throwable, mid));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
            } else if (text != nullptr) {
                message = jstring_to_utf8(env, text);
                env->DeleteLocalRef(text);
            }
        }
        env->DeleteLocalRef(cls);
    }
    env->DeleteLocalRef(throwable);
    return message;
}

/* ------------------------------------------------------------ 宿主 JS 函数 */

JSValue js_host_sync(JSContext* ctx, JSValueConst this_val, int argc, JSValueConst* argv) {
    (void)this_val;
    auto* state = static_cast<EvalState*>(JS_GetRuntimeOpaque(JS_GetRuntime(ctx)));
    if (state == nullptr || state->host == nullptr) {
        return JS_ThrowInternalError(ctx, "宿主不可用");
    }
    if (argc < 2) return JS_ThrowTypeError(ctx, "__hb_sync 需要 method 与 argsJson");
    const char* raw_method = JS_ToCString(ctx, argv[0]);
    const char* raw_args = JS_ToCString(ctx, argv[1]);
    std::string method = raw_method != nullptr ? raw_method : "";
    std::string args = raw_args != nullptr ? raw_args : "[]";
    if (raw_method != nullptr) JS_FreeCString(ctx, raw_method);
    if (raw_args != nullptr) JS_FreeCString(ctx, raw_args);

    JNIEnv* env = state->env;
    jstring j_method = utf8_to_jstring(env, method);
    jstring j_args = utf8_to_jstring(env, args);
    auto j_result = static_cast<jstring>(
        env->CallObjectMethod(state->host, state->sync_mid, j_method, j_args));
    env->DeleteLocalRef(j_method);
    env->DeleteLocalRef(j_args);
    if (env->ExceptionCheck()) {
        const std::string detail = take_java_exception(env);
        return JS_ThrowInternalError(ctx, "宿主调用失败：%s", detail.c_str());
    }
    const std::string result = jstring_to_utf8(env, j_result);
    if (j_result != nullptr) env->DeleteLocalRef(j_result);
    return JS_NewStringLen(ctx, result.data(), result.size());
}

JSValue js_host_http(JSContext* ctx, JSValueConst this_val, int argc, JSValueConst* argv) {
    (void)this_val;
    auto* state = static_cast<EvalState*>(JS_GetRuntimeOpaque(JS_GetRuntime(ctx)));
    if (state == nullptr || state->host == nullptr) {
        return JS_ThrowInternalError(ctx, "宿主不可用");
    }
    if (argc < 1) return JS_ThrowTypeError(ctx, "__hb_http 需要 requestJson");
    const char* raw_req = JS_ToCString(ctx, argv[0]);
    std::string request_json = raw_req != nullptr ? raw_req : "{}";
    if (raw_req != nullptr) JS_FreeCString(ctx, raw_req);

    JSValue resolving[2];
    JSValue promise = JS_NewPromiseCapability(ctx, resolving);
    if (JS_IsException(promise)) return promise;

    long long id = 0;
    {
        std::lock_guard<std::mutex> lock(state->session->queue_mutex);
        id = state->session->next_id++;
    }
    state->pending.emplace(id, PendingCall{resolving[0], resolving[1]});

    JNIEnv* env = state->env;
    jstring j_req = utf8_to_jstring(env, request_json);
    env->CallVoidMethod(state->host, state->http_mid, static_cast<jlong>(id), j_req);
    env->DeleteLocalRef(j_req);
    if (env->ExceptionCheck()) {
        const std::string detail = take_java_exception(env);
        auto it = state->pending.find(id);
        if (it != state->pending.end()) {
            reject_pending(ctx, it->second, "宿主调用失败：" + detail);
            JS_FreeValue(ctx, it->second.resolve);
            JS_FreeValue(ctx, it->second.reject);
            state->pending.erase(it);
        }
    }
    return promise;
}

JSValue js_host_sleep(JSContext* ctx, JSValueConst this_val, int argc, JSValueConst* argv) {
    (void)this_val;
    auto* state = static_cast<EvalState*>(JS_GetRuntimeOpaque(JS_GetRuntime(ctx)));
    if (state == nullptr || state->host == nullptr) {
        return JS_ThrowInternalError(ctx, "宿主不可用");
    }
    double ms = 0;
    if (argc >= 1) {
        if (JS_ToFloat64(ctx, &ms, argv[0]) < 0) return JS_EXCEPTION;
    }
    if (!(ms >= 0)) ms = 0;
    if (ms > 60'000) ms = 60'000;

    JSValue resolving[2];
    JSValue promise = JS_NewPromiseCapability(ctx, resolving);
    if (JS_IsException(promise)) return promise;

    long long id = 0;
    {
        std::lock_guard<std::mutex> lock(state->session->queue_mutex);
        id = state->session->next_id++;
    }
    state->pending.emplace(id, PendingCall{resolving[0], resolving[1]});

    JNIEnv* env = state->env;
    env->CallVoidMethod(state->host, state->timer_mid, static_cast<jlong>(id), static_cast<jlong>(ms));
    if (env->ExceptionCheck()) {
        const std::string detail = take_java_exception(env);
        auto it = state->pending.find(id);
        if (it != state->pending.end()) {
            reject_pending(ctx, it->second, "宿主调用失败：" + detail);
            JS_FreeValue(ctx, it->second.resolve);
            JS_FreeValue(ctx, it->second.reject);
            state->pending.erase(it);
        }
    }
    return promise;
}

void register_host_functions(JSContext* ctx) {
    JSValue global = JS_GetGlobalObject(ctx);
    JS_SetPropertyStr(ctx, global, "__hb_sync", JS_NewCFunction(ctx, js_host_sync, "__hb_sync", 2));
    JS_SetPropertyStr(ctx, global, "__hb_http", JS_NewCFunction(ctx, js_host_http, "__hb_http", 1));
    JS_SetPropertyStr(ctx, global, "__hb_sleep", JS_NewCFunction(ctx, js_host_sleep, "__hb_sleep", 1));
    JS_FreeValue(ctx, global);
}

/* ------------------------------------------------------------ 事件循环 */

// 返回 0 正常、1 出错；error_out 记录错误。
int drain_jobs(JSRuntime* rt, JSContext* fallback_ctx, std::string* error_out) {
    for (;;) {
        JSContext* job_ctx = nullptr;
        const int result = JS_ExecutePendingJob(rt, &job_ctx);
        if (result == 0) return 0;
        if (result < 0) {
            JSContext* ctx = job_ctx != nullptr ? job_ctx : fallback_ctx;
            JSValue exception = JS_GetException(ctx);
            *error_out = js_error_to_utf8(ctx, exception);
            JS_FreeValue(ctx, exception);
            return 1;
        }
    }
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_heybox_checkin_core_script_QuickJsSession_nativeNew(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return reinterpret_cast<jlong>(new SessionHandle());
}

extern "C" JNIEXPORT void JNICALL
Java_com_heybox_checkin_core_script_QuickJsSession_nativeRetain(JNIEnv* env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    retain_session(reinterpret_cast<SessionHandle*>(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_com_heybox_checkin_core_script_QuickJsSession_nativeRelease(JNIEnv* env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    release_session(reinterpret_cast<SessionHandle*>(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_com_heybox_checkin_core_script_QuickJsSession_nativeCancel(JNIEnv* env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    auto* session = reinterpret_cast<SessionHandle*>(handle);
    if (session == nullptr) return;
    session->cancel.store(true, std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> lock(session->queue_mutex);
        session->queue_cv.notify_all();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_heybox_checkin_core_script_QuickJsSession_nativeClose(JNIEnv* env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    auto* session = reinterpret_cast<SessionHandle*>(handle);
    if (session == nullptr) return;
    {
        std::lock_guard<std::mutex> lock(session->state_mutex);
        session->closed.store(true, std::memory_order_release);
        session->cancel.store(true, std::memory_order_relaxed);
    }
    {
        std::lock_guard<std::mutex> lock(session->queue_mutex);
        session->queue_cv.notify_all();
    }
    release_session(session);
}

extern "C" JNIEXPORT void JNICALL
Java_com_heybox_checkin_core_script_QuickJsSession_nativeHttpDone(
    JNIEnv* env,
    jobject thiz,
    jlong handle,
    jlong id,
    jboolean ok,
    jstring payload) {
    (void)thiz;
    auto* session = reinterpret_cast<SessionHandle*>(handle);
    if (session == nullptr) return;
    HostResult result{
        static_cast<long long>(id),
        ok == JNI_TRUE,
        jstring_to_utf8(env, payload),
    };
    {
        std::lock_guard<std::mutex> lock(session->queue_mutex);
        session->queue.push_back(std::move(result));
    }
    session->queue_cv.notify_all();
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_heybox_checkin_core_script_QuickJsSession_nativeEval(
    JNIEnv* env,
    jobject thiz,
    jlong handle,
    jstring source,
    jlong timeout_ms,
    jlong memory_limit_bytes,
    jlong stack_limit_bytes,
    jobject host) {
    (void)thiz;
    auto* session = reinterpret_cast<SessionHandle*>(handle);
    if (session == nullptr) return make_result(env, "error", "session closed");

    const std::string source_utf8 = jstring_to_utf8(env, source);
    if (env->ExceptionCheck()) return nullptr;

    std::lock_guard<std::mutex> lock(session->eval_mutex);
    {
        std::lock_guard<std::mutex> state_lock(session->state_mutex);
        if (session->closed.load(std::memory_order_acquire)) {
            return make_result(env, "error", "session closed");
        }
        session->cancel.store(false, std::memory_order_relaxed);
    }
    {
        std::lock_guard<std::mutex> queue_lock(session->queue_mutex);
        session->queue.clear();
    }

    EvalState state;
    state.session = session;
    state.deadline = Clock::now() + std::chrono::milliseconds(timeout_ms > 0 ? timeout_ms : 1);
    state.env = env;
    state.host = host;
    if (host != nullptr) {
        jclass host_class = env->GetObjectClass(host);
        state.sync_mid = env->GetMethodID(host_class, "sync", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
        state.http_mid = env->GetMethodID(host_class, "startHttp", "(JLjava/lang/String;)V");
        state.timer_mid = env->GetMethodID(host_class, "startTimer", "(JJ)V");
        env->DeleteLocalRef(host_class);
        if (env->ExceptionCheck()) {
            take_java_exception(env);
            return make_result(env, "error", "host interface invalid");
        }
    }

    JSRuntime* rt = JS_NewRuntime();
    if (rt == nullptr) return make_result(env, "oom", "JS_NewRuntime failed");
    JS_SetMemoryLimit(rt, static_cast<size_t>(memory_limit_bytes > 0 ? memory_limit_bytes : 1));
    JS_SetMaxStackSize(rt, static_cast<size_t>(stack_limit_bytes > 0 ? stack_limit_bytes : 1));
    JS_SetInterruptHandler(rt, interrupt_handler, &state);
    JS_SetRuntimeOpaque(rt, &state);

    JSContext* ctx = JS_NewContext(rt);
    if (ctx == nullptr) {
        JS_FreeRuntime(rt);
        return make_result(env, "oom", "JS_NewContext failed");
    }
    register_host_functions(ctx);

    JSValue value = JS_Eval(
        ctx,
        source_utf8.c_str(),
        source_utf8.size(),
        "<script>",
        JS_EVAL_TYPE_GLOBAL);

    const char* status = "ok";
    std::string payload;

    if (JS_IsException(value)) {
        JSValue exception = JS_GetException(ctx);
        payload = js_error_to_utf8(ctx, exception);
        JS_FreeValue(ctx, exception);
        if (session->cancel.load(std::memory_order_relaxed)) {
            status = "cancelled";
        } else if (Clock::now() >= state.deadline) {
            status = "timeout";
        } else if (payload.find("out of memory") != std::string::npos) {
            status = "oom";
        } else if (payload.find("Maximum call stack") != std::string::npos) {
            status = "stack";
        } else {
            status = "error";
        }
    } else if (JS_IsPromise(value)) {
        // 异步脚本：驱动微任务与宿主回调，直到 Promise 落定或超时/取消。
        for (;;) {
            if (session->cancel.load(std::memory_order_relaxed)) {
                status = "cancelled";
                payload = "脚本已取消";
                break;
            }
            if (Clock::now() >= state.deadline) {
                status = "timeout";
                payload = "脚本执行超时";
                break;
            }
            std::string job_error;
            if (drain_jobs(rt, ctx, &job_error) != 0) {
                payload = job_error;
                if (payload.find("out of memory") != std::string::npos) {
                    status = "oom";
                } else if (payload.find("Maximum call stack") != std::string::npos) {
                    status = "stack";
                } else {
                    status = "error";
                }
                break;
            }
            const JSPromiseStateEnum promise_state = JS_PromiseState(ctx, value);
            if (promise_state == JS_PROMISE_FULFILLED) {
                JSValue result = JS_PromiseResult(ctx, value);
                payload = js_value_to_utf8(ctx, result);
                JS_FreeValue(ctx, result);
                status = "ok";
                break;
            }
            if (promise_state == JS_PROMISE_REJECTED) {
                JSValue reason = JS_PromiseResult(ctx, value);
                payload = js_error_to_utf8(ctx, reason);
                JS_FreeValue(ctx, reason);
                if (session->cancel.load(std::memory_order_relaxed)) {
                    status = "cancelled";
                } else if (Clock::now() >= state.deadline) {
                    status = "timeout";
                } else if (payload.find("out of memory") != std::string::npos) {
                    status = "oom";
                } else if (payload.find("Maximum call stack") != std::string::npos) {
                    status = "stack";
                } else {
                    status = "error";
                }
                break;
            }
            if (promise_state != JS_PROMISE_PENDING) {
                status = "error";
                payload = "脚本没有返回 Promise";
                break;
            }

            // 取出已完成的宿主回调（HTTP / sleep）。
            HostResult host_result;
            bool has_result = false;
            {
                std::lock_guard<std::mutex> queue_lock(session->queue_mutex);
                if (!session->queue.empty()) {
                    host_result = std::move(session->queue.front());
                    session->queue.pop_front();
                    has_result = true;
                }
            }
            if (has_result) {
                auto it = state.pending.find(host_result.id);
                if (it != state.pending.end()) {
                    if (host_result.ok) {
                        JSValue argument = JS_NewStringLen(
                            ctx, host_result.payload.data(), host_result.payload.size());
                        JSValue ret = JS_Call(ctx, it->second.resolve, JS_UNDEFINED, 1, &argument);
                        JS_FreeValue(ctx, ret);
                        JS_FreeValue(ctx, argument);
                    } else {
                        reject_pending(ctx, it->second, host_result.payload);
                    }
                    JS_FreeValue(ctx, it->second.resolve);
                    JS_FreeValue(ctx, it->second.reject);
                    state.pending.erase(it);
                }
                continue;
            }

            if (state.pending.empty()) {
                status = "error";
                payload = "脚本 Promise 永远不会完成（没有待处理的宿主调用）";
                break;
            }

            std::unique_lock<std::mutex> queue_lock(session->queue_mutex);
            session->queue_cv.wait_until(queue_lock, state.deadline, [&]() {
                return !session->queue.empty() ||
                    session->cancel.load(std::memory_order_relaxed);
            });
        }
    } else {
        const char* raw_value = JS_ToCString(ctx, value);
        payload = raw_value != nullptr ? raw_value : "";
        if (raw_value != nullptr) JS_FreeCString(ctx, raw_value);
    }

    clear_pending(ctx, &state);
    JS_FreeValue(ctx, value);
    JS_FreeContext(ctx);
    JS_FreeRuntime(rt);
    return make_result(env, status, payload);
}
