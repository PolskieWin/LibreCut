#include <jni.h>
#include <string>
#include <vector>
#include <sstream>
#include <cmath>
#include <algorithm>
#include <android/log.h>
#include "whisper.h"

#define LOG_TAG "LibreCutWhisper"

static std::string escape_json(const std::string& input) {
    std::string out;
    out.reserve(input.size() + 8);
    for (unsigned char c : input) {
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += " "; break;
            case '\r': break;
            case '\t': out += " "; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += static_cast<char>(c);
                }
        }
    }
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_librecut_ai_WhisperNative_transcribePcm16k(
    JNIEnv* env,
    jclass /* clazz */,
    jstring jModelPath,
    jfloatArray jPcm,
    jstring jLanguage
) {
    if (!jModelPath || !jPcm) {
        return env->NewStringUTF("[]");
    }

    const char* modelPath = env->GetStringUTFChars(jModelPath, nullptr);
    const char* lang = jLanguage ? env->GetStringUTFChars(jLanguage, nullptr) : "auto";
    jsize len = env->GetArrayLength(jPcm);
    if (!modelPath || len <= 0) {
        if (modelPath) env->ReleaseStringUTFChars(jModelPath, modelPath);
        if (jLanguage && lang) env->ReleaseStringUTFChars(jLanguage, lang);
        return env->NewStringUTF("[]");
    }

    std::vector<float> pcm(static_cast<size_t>(len));
    env->GetFloatArrayRegion(jPcm, 0, len, pcm.data());

    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    whisper_context* ctx = whisper_init_from_file_with_params(modelPath, cparams);
    env->ReleaseStringUTFChars(jModelPath, modelPath);

    if (!ctx) {
        __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, "Failed to load Whisper model");
        if (jLanguage && lang) env->ReleaseStringUTFChars(jLanguage, lang);
        return env->NewStringUTF("[]");
    }

    whisper_full_params wparams = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wparams.print_progress = false;
    wparams.print_realtime = false;
    wparams.print_timestamps = false;
    wparams.print_special = false;
    wparams.single_segment = false;
    wparams.max_len = 36;
    wparams.split_on_word = true;
    wparams.n_threads = std::max(1, std::min(4, 4));
    if (lang && std::string(lang) != "auto" && std::strlen(lang) > 0) {
        wparams.language = lang;
    } else {
        wparams.language = "auto";
    }

    std::ostringstream json;
    json << "[";
    if (whisper_full(ctx, wparams, pcm.data(), static_cast<int>(pcm.size())) == 0) {
        const int n_segments = whisper_full_n_segments(ctx);
        bool first = true;
        for (int i = 0; i < n_segments; ++i) {
            const char* raw_text = whisper_full_get_segment_text(ctx, i);
            if (!raw_text) continue;
            std::string text(raw_text);
            // Trim leading/trailing whitespace
            size_t s = text.find_first_not_of(" \t\r\n");
            if (s == std::string::npos) continue;
            size_t e = text.find_last_not_of(" \t\r\n");
            text = text.substr(s, e - s + 1);
            if (text.empty()) continue;

            int64_t t0_us = static_cast<int64_t>(whisper_full_get_segment_t0(ctx, i)) * 10000LL;
            int64_t t1_us = static_cast<int64_t>(whisper_full_get_segment_t1(ctx, i)) * 10000LL;
            if (t1_us <= t0_us) t1_us = t0_us + 800000LL;

            if (!first) json << ",";
            first = false;
            json << "{\"index\":" << (i + 1)
                 << ",\"start_us\":" << t0_us
                 << ",\"end_us\":" << t1_us
                 << ",\"text\":\"" << escape_json(text) << "\"}";
        }
    } else {
        __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, "whisper_full failed");
    }
    json << "]";

    whisper_free(ctx);
    if (jLanguage && lang) env->ReleaseStringUTFChars(jLanguage, lang);
    return env->NewStringUTF(json.str().c_str());
}
