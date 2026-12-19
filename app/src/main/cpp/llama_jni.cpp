// app/src/main/cpp/llama_jni.cpp
//
// Ponte JNI minima entre Kotlin (com.jarvis.assistant.ai.LlamaBridge) e o llama.cpp.
// Compatível com a API do llama.cpp tag b6013 (llama_model_load_from_file,
// llama_init_from_model, llama_vocab_*, llama_memory_clear...).
//
// Textos trafegam como UTF-8 puro em ByteArray (e não como jstring) porque o
// "modified UTF-8" do JNI quebra com emojis e caracteres de 4 bytes.

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#define LOG_TAG "JarvisLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct Engine {
    llama_model         * model = nullptr;
    llama_context       * ctx   = nullptr;
    const llama_vocab   * vocab = nullptr;
    int                   n_ctx   = 0;
    int                   n_batch = 512;
    std::atomic<bool>     cancel{false};
};

std::string    g_last_error;
std::once_flag g_backend_once;

void llama_log_to_android(ggml_log_level level, const char * text, void *) {
    int prio = ANDROID_LOG_INFO;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
        case GGML_LOG_LEVEL_DEBUG: prio = ANDROID_LOG_DEBUG; break;
        default: break;
    }
    __android_log_print(prio, LOG_TAG, "%s", text);
}

// Retorna quantos bytes do início de `s` formam UTF-8 completo. O restante
// (caractere cortado no meio por um token) fica guardado até o próximo token.
size_t valid_utf8_prefix(const std::string & s) {
    const size_t n = s.size();
    size_t i = n;
    int back = 0;
    while (i > 0 && back < 4) {
        const unsigned char c = static_cast<unsigned char>(s[i - 1]);
        if ((c & 0xC0) == 0x80) {      // byte de continuação: volta mais um
            --i;
            ++back;
            continue;
        }
        size_t need = 1;
        if (c >= 0xF0)      need = 4;
        else if (c >= 0xE0) need = 3;
        else if (c >= 0xC0) need = 2;
        const size_t have = n - (i - 1);
        return (have < need) ? (i - 1) : n;
    }
    return n;
}

// Entrega bytes UTF-8 ao Kotlin: TokenCallback.onToken(byte[]) -> boolean
// (false = parar a geração).
bool emit_bytes(JNIEnv * env, jobject cb, jmethodID mid, const char * data, size_t len) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(len));
    if (arr == nullptr) return false;
    env->SetByteArrayRegion(arr, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte *>(data));
    const jboolean keep_going = env->CallBooleanMethod(cb, mid, arr);
    env->DeleteLocalRef(arr);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    return keep_going == JNI_TRUE;
}

} // namespace

extern "C" {

// ---------------------------------------------------------------------------
// long nativeLoad(String modelPath, int nCtx, int nThreads)  -> 0 em caso de erro
// ---------------------------------------------------------------------------
JNIEXPORT jlong JNICALL
Java_com_jarvis_assistant_ai_LlamaBridge_nativeLoad(JNIEnv * env, jobject /*thiz*/,
                                                    jstring jpath, jint nCtx, jint nThreads) {
    std::call_once(g_backend_once, [] {
        llama_log_set(llama_log_to_android, nullptr);
        llama_backend_init();
    });

    const char * cpath = env->GetStringUTFChars(jpath, nullptr);
    const std::string path(cpath);
    env->ReleaseStringUTFChars(jpath, cpath);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;      // só CPU
    mparams.use_mmap     = true;   // o arquivo de 2,7 GB é mapeado, não copiado para a RAM
    mparams.use_mlock    = false;

    LOGI("Carregando modelo: %s", path.c_str());
    llama_model * model = llama_model_load_from_file(path.c_str(), mparams);
    if (model == nullptr) {
        g_last_error = "Falha ao carregar o modelo GGUF (arquivo invalido ou memoria insuficiente).";
        LOGE("%s", g_last_error.c_str());
        return 0;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx           = static_cast<uint32_t>(nCtx);
    cparams.n_batch         = 512;
    cparams.n_ubatch        = 512;
    cparams.n_threads       = nThreads;
    cparams.n_threads_batch = nThreads;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (ctx == nullptr) {
        g_last_error = "Falha ao criar o contexto de inferencia (tente reduzir o contexto).";
        LOGE("%s", g_last_error.c_str());
        llama_model_free(model);
        return 0;
    }

    auto * e   = new Engine();
    e->model   = model;
    e->ctx     = ctx;
    e->vocab   = llama_model_get_vocab(model);
    e->n_ctx   = static_cast<int>(llama_n_ctx(ctx));
    e->n_batch = static_cast<int>(cparams.n_batch);

    LOGI("Modelo pronto. n_ctx=%d threads=%d", e->n_ctx, nThreads);
    return reinterpret_cast<jlong>(e);
}

// ---------------------------------------------------------------------------
// int nativeGenerate(long handle, byte[] prompt, int maxTokens,
//                    float temperature, float topP, TokenCallback cb)
//   >= 0 : quantidade de tokens gerados
//     -1 : erro (veja nativeLastError)
//     -2 : prompt grande demais para o contexto (Kotlin deve encurtar o historico)
// ---------------------------------------------------------------------------
JNIEXPORT jint JNICALL
Java_com_jarvis_assistant_ai_LlamaBridge_nativeGenerate(JNIEnv * env, jobject /*thiz*/,
                                                        jlong handle, jbyteArray jprompt,
                                                        jint maxTokens, jfloat temperature,
                                                        jfloat topP, jobject callback) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr) {
        g_last_error = "Modelo nao carregado.";
        return -1;
    }
    e->cancel.store(false);

    // --- prompt (UTF-8) ---
    const jsize plen = env->GetArrayLength(jprompt);
    std::string prompt(static_cast<size_t>(plen), '\0');
    env->GetByteArrayRegion(jprompt, 0, plen, reinterpret_cast<jbyte *>(&prompt[0]));

    // --- tokenizacao: parse_special=true para reconhecer <|start_header_id|> etc.;
    //     add_special=false porque o template já traz <|begin_of_text|> ---
    int n_tokens = llama_tokenize(e->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                                  nullptr, 0, /*add_special=*/false, /*parse_special=*/true);
    if (n_tokens < 0) n_tokens = -n_tokens;
    if (n_tokens <= 0) {
        g_last_error = "Prompt vazio ou falha na tokenizacao.";
        return -1;
    }
    std::vector<llama_token> tokens(static_cast<size_t>(n_tokens));
    if (llama_tokenize(e->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                       tokens.data(), n_tokens, false, true) < 0) {
        g_last_error = "Falha na tokenizacao do prompt.";
        return -1;
    }
    if (n_tokens + 16 >= e->n_ctx) {
        g_last_error = "Prompt maior que o contexto.";
        return -2;
    }
    const int budget = std::min<int>(maxTokens, e->n_ctx - n_tokens - 1);

    // --- cada resposta recomeça do zero (o Kotlin reenvia o histórico no prompt) ---
    llama_memory_clear(llama_get_memory(e->ctx), true);

    // --- processa o prompt em blocos de n_batch ---
    for (int i = 0; i < n_tokens; i += e->n_batch) {
        const int count = std::min(e->n_batch, n_tokens - i);
        llama_batch batch = llama_batch_get_one(tokens.data() + i, count);
        if (llama_decode(e->ctx, batch) != 0) {
            g_last_error = "llama_decode falhou ao processar o prompt.";
            LOGE("%s", g_last_error.c_str());
            return -1;
        }
        if (e->cancel.load()) return 0;
    }

    // --- amostragem ---
    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(256, 1.1f, 0.0f, 0.0f));
    if (temperature <= 0.01f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    jclass    cbClass = env->GetObjectClass(callback);
    jmethodID onToken = env->GetMethodID(cbClass, "onToken", "([B)Z");

    std::string pending;     // bytes ainda sem UTF-8 completo
    int  generated = 0;
    int  result    = 0;
    bool stop      = false;

    while (generated < budget && !stop && !e->cancel.load()) {
        llama_token tok = llama_sampler_sample(smpl, e->ctx, -1);

        // <|eot_id|> / <|end_of_text|> / <|eom_id|> => fim da resposta
        if (llama_vocab_is_eog(e->vocab, tok)) break;

        char piece[256];
        const int plen2 = llama_token_to_piece(e->vocab, tok, piece, sizeof(piece), 0, /*special=*/false);
        if (plen2 > 0) pending.append(piece, static_cast<size_t>(plen2));

        const size_t cut = valid_utf8_prefix(pending);
        if (cut > 0) {
            if (!emit_bytes(env, callback, onToken, pending.data(), cut)) stop = true;
            pending.erase(0, cut);
        }
        ++generated;
        if (stop) break;

        llama_batch next = llama_batch_get_one(&tok, 1);
        if (llama_decode(e->ctx, next) != 0) {
            g_last_error = "llama_decode falhou durante a geracao.";
            LOGE("%s", g_last_error.c_str());
            result = -1;
            break;
        }
    }

    // sobra de bytes (só se a geração terminou no meio de um caractere)
    if (!pending.empty() && !stop && !e->cancel.load() && result == 0) {
        emit_bytes(env, callback, onToken, pending.data(), pending.size());
    }

    llama_sampler_free(smpl);
    env->DeleteLocalRef(cbClass);
    return result < 0 ? result : generated;
}

// ---------------------------------------------------------------------------
JNIEXPORT void JNICALL
Java_com_jarvis_assistant_ai_LlamaBridge_nativeCancel(JNIEnv *, jobject, jlong handle) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (e != nullptr) e->cancel.store(true);
}

JNIEXPORT void JNICALL
Java_com_jarvis_assistant_ai_LlamaBridge_nativeUnload(JNIEnv *, jobject, jlong handle) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr) return;
    e->cancel.store(true);
    if (e->ctx   != nullptr) llama_free(e->ctx);
    if (e->model != nullptr) llama_model_free(e->model);
    delete e;
    LOGI("Modelo descarregado.");
}

JNIEXPORT jstring JNICALL
Java_com_jarvis_assistant_ai_LlamaBridge_nativeLastError(JNIEnv * env, jobject) {
    return env->NewStringUTF(g_last_error.c_str());   // mensagens sempre ASCII
}

} // extern "C"
