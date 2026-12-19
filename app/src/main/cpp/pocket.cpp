#include <jni.h>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>
#include "llama.h"
#include "mtmd-helper.h"

namespace {
struct Turn {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    mtmd_context *vision = nullptr;
    llama_sampler *sampler = nullptr;
    llama_pos pos = 0;
    ~Turn() {
        if (sampler) llama_sampler_free(sampler);
        if (vision) mtmd_free(vision);
        if (ctx) llama_free(ctx);
        if (model) llama_model_free(model);
    }
};

std::string path(JNIEnv *env, jstring value) {
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) throw std::runtime_error("Cannot read model path");
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

std::string bytes(JNIEnv *env, jbyteArray value) {
    std::string out(env->GetArrayLength(value), '\0');
    env->GetByteArrayRegion(value, 0, out.size(), reinterpret_cast<jbyte *>(out.data()));
    return out;
}

void fail(JNIEnv *env, const char *message) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}
}

extern "C" JNIEXPORT jlong JNICALL Java_com_personalassistant_NativeSession_prepare(
    JNIEnv *env, jobject, jstring model, jstring projector, jbyteArray prompt, jbyteArray image,
    jint threads, jint context, jint limit) {
    try {
        static const bool ready = [] { llama_backend_init(); return true; }();
        (void) ready;
        auto turn = std::make_unique<Turn>();
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        turn->model = llama_model_load_from_file(path(env, model).c_str(), mp);
        if (!turn->model) throw std::runtime_error("Cannot load language model");
        auto cp = llama_context_default_params();
        cp.n_ctx = context;
        cp.n_batch = 512;
        cp.n_threads = cp.n_threads_batch = threads;
        turn->ctx = llama_init_from_model(turn->model, cp);
        if (!turn->ctx) throw std::runtime_error("Cannot create inference context");
        auto vp = mtmd_context_params_default();
        vp.use_gpu = false;
        vp.warmup = false;
        vp.n_threads = threads;
        turn->vision = mtmd_init_from_file(path(env, projector).c_str(), turn->model, vp);
        if (!turn->vision) throw std::runtime_error("Cannot load matching vision projector");

        std::unique_ptr<mtmd_bitmap, decltype(&mtmd_bitmap_free)> bitmap(nullptr, mtmd_bitmap_free);
        std::string content = bytes(env, prompt);
        if (image) {
            auto data = bytes(env, image);
            auto media = mtmd_helper_bitmap_init_from_buf(turn->vision,
                reinterpret_cast<const unsigned char *>(data.data()), data.size(), false,
                mtmd_helper_init_opt_default());
            bitmap.reset(media.bitmap);
            if (media.video_ctx) mtmd_helper_video_free(media.video_ctx);
            if (!bitmap || media.video_ctx) throw std::runtime_error("Expected a JPEG image");
            content = std::string(mtmd_default_marker()) + "\n" + content;
        }

        // Both supported checkpoints use Qwen ChatML. End the empty thinking block explicitly.
        const char *tmpl = llama_model_chat_template(turn->model, nullptr);
        if (!tmpl) throw std::runtime_error("Missing embedded chat template");
        llama_chat_message msg{"user", content.c_str()};
        std::vector<char> formatted(content.size() + 4096);
        int size = llama_chat_apply_template(tmpl, &msg, 1, true, formatted.data(), formatted.size());
        if (size <= 0 || size >= int(formatted.size())) throw std::runtime_error("Unsupported chat template");
        std::string chat(formatted.data(), size);
        if (chat.find("</think>") == std::string::npos) {
            if (chat.find("<think>") == std::string::npos) chat += "<think>\n";
            chat += "\n</think>\n\n";
        }
        mtmd_input_text input{chat.c_str(), chat.size(), true, true};
        std::unique_ptr<mtmd_input_chunks, decltype(&mtmd_input_chunks_free)> chunks(
            mtmd_input_chunks_init(), mtmd_input_chunks_free);
        const mtmd_bitmap *ptr = bitmap.get();
        if (!chunks || mtmd_tokenize(turn->vision, chunks.get(), &input, &ptr, image ? 1 : 0))
            throw std::runtime_error("Image and prompt tokenization failed");
        if (mtmd_helper_get_n_tokens(chunks.get()) + limit > size_t(context))
            throw std::runtime_error("Shorten the question or remove the attached note");
        if (mtmd_helper_eval_chunks(turn->vision, turn->ctx, chunks.get(), 0, 0, cp.n_batch, true, &turn->pos))
            throw std::runtime_error("Image evaluation failed");
        turn->sampler = llama_sampler_init_greedy();
        if (!turn->sampler) throw std::runtime_error("Cannot initialize sampler");
        return reinterpret_cast<jlong>(turn.release());
    } catch (const std::exception &e) {
        fail(env, e.what());
        return 0;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_personalassistant_NativeSession_next(
    JNIEnv *env, jobject, jlong handle) {
    auto &turn = *reinterpret_cast<Turn *>(handle);
    try {
        auto token = llama_sampler_sample(turn.sampler, turn.ctx, -1);
        auto vocab = llama_model_get_vocab(turn.model);
        if (llama_vocab_is_eog(vocab, token)) return nullptr;
        char piece[4096];
        int n = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (n < 0) throw std::runtime_error("Invalid token piece");
        std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)> batch(
            llama_batch_ext_init(turn.ctx), llama_batch_ext_free);
        if (!batch || llama_batch_ext_add_token(batch.get(), 0, token) != 0 ||
            !llama_batch_ext_set_pos(batch.get(), 0, &turn.pos) ||
            !llama_batch_ext_set_output_logits(batch.get(), 0, true) ||
            llama_process(turn.ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()))
            throw std::runtime_error("Decoding failed");
        ++turn.pos;
        auto output = env->NewByteArray(n);
        if (output) env->SetByteArrayRegion(output, 0, n, reinterpret_cast<const jbyte *>(piece));
        return output;
    } catch (const std::exception &e) {
        fail(env, e.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_personalassistant_NativeSession_release(
    JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Turn *>(handle);
}
