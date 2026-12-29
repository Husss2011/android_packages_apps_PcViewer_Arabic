// Viewer's text recognition: Tesseract (external/tesseract, LSTM engine) on a bitmap the app decoded. The words
// go back as UTF-8 lines "block\tparagraph\tline\tleft\ttop\tright\tbottom\tword" (core OcrResults parses them);
// UTF-8 bytes rather than a jstring, since NewStringUTF wants modified UTF-8 and words may hold any character.

#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>

#include <memory>
#include <string>

#include <tesseract/baseapi.h>
#include <tesseract/resultiterator.h>

namespace {

constexpr const char* kTag = "PcViewerOcr";

tesseract::TessBaseAPI* engineOf(jlong handle) {
    return reinterpret_cast<tesseract::TessBaseAPI*>(handle);
}

class Utf8Chars {
  public:
    Utf8Chars(JNIEnv* env, jstring text)
        : env_(env), text_(text), chars_(env->GetStringUTFChars(text, nullptr)) {}
    ~Utf8Chars() {
        if (chars_ != nullptr) env_->ReleaseStringUTFChars(text_, chars_);
    }
    Utf8Chars(const Utf8Chars&) = delete;
    Utf8Chars& operator=(const Utf8Chars&) = delete;
    const char* get() const { return chars_; }

  private:
    JNIEnv* env_;
    jstring text_;
    const char* chars_;
};

// Counters that only grow along the page: a word's block, paragraph and line.
struct Place {
    int block = -1;
    int paragraph = -1;
    int line = -1;

    void advance(const tesseract::ResultIterator& it) {
        if (it.IsAtBeginningOf(tesseract::RIL_BLOCK)) ++block;
        if (it.IsAtBeginningOf(tesseract::RIL_PARA)) ++paragraph;
        if (it.IsAtBeginningOf(tesseract::RIL_TEXTLINE)) ++line;
    }
};

// Tabs and line breaks separate the fields: none may stay inside a word.
std::string cleanWord(const char* text) {
    std::string word(text);
    for (char& c : word) {
        if (c == '\t' || c == '\n' || c == '\r') c = ' ';
    }
    return word;
}

void appendWord(std::string& out, const Place& place, int box[4], const std::string& word) {
    out += std::to_string(place.block) + '\t' + std::to_string(place.paragraph) + '\t' +
           std::to_string(place.line) + '\t' + std::to_string(box[0]) + '\t' + std::to_string(box[1]) + '\t' +
           std::to_string(box[2]) + '\t' + std::to_string(box[3]) + '\t' + word + '\n';
}

std::string readWords(tesseract::TessBaseAPI& engine) {
    std::string out;
    std::unique_ptr<tesseract::ResultIterator> it(engine.GetIterator());
    if (!it) return out;
    Place place;
    do {
        place.advance(*it);
        if (it->Empty(tesseract::RIL_WORD)) continue;
        std::unique_ptr<char[]> text(it->GetUTF8Text(tesseract::RIL_WORD));
        int box[4];
        if (!text || !it->BoundingBox(tesseract::RIL_WORD, &box[0], &box[1], &box[2], &box[3])) continue;
        appendWord(out, place, box, cleanWord(text.get()));
    } while (it->Next(tesseract::RIL_WORD));
    return out;
}

jbyteArray toBytes(JNIEnv* env, const std::string& text) {
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(text.size()));
    if (bytes == nullptr) return nullptr;
    env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(text.size()), reinterpret_cast<const jbyte*>(text.data()));
    return bytes;
}

// Hands the bitmap's pixels to Tesseract, which copies them; false when the bitmap is not RGBA_8888.
bool setImage(JNIEnv* env, tesseract::TessBaseAPI& engine, jobject bitmap) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return false;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return false;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return false;
    engine.SetImage(static_cast<const unsigned char*>(pixels), static_cast<int>(info.width),
                    static_cast<int>(info.height), 4, static_cast<int>(info.stride));
    AndroidBitmap_unlockPixels(env, bitmap);
    return true;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL Java_org_lineageos_pcviewer_OcrNative_nativeOpen(
        JNIEnv* env, jclass, jstring dataDir, jstring languages) {
    Utf8Chars dir(env, dataDir);
    Utf8Chars codes(env, languages);
    if (dir.get() == nullptr || codes.get() == nullptr) return 0;
    auto engine = std::make_unique<tesseract::TessBaseAPI>();
    if (engine->Init(dir.get(), codes.get(), tesseract::OEM_LSTM_ONLY) != 0) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "cannot load the language files %s", codes.get());
        return 0;
    }
    // Screenshots and photos hold columns, captions and scattered labels: let Tesseract find the blocks.
    engine->SetPageSegMode(tesseract::PSM_AUTO);
    return reinterpret_cast<jlong>(engine.release());
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_org_lineageos_pcviewer_OcrNative_nativeRead(
        JNIEnv* env, jclass, jlong handle, jobject bitmap) {
    tesseract::TessBaseAPI* engine = engineOf(handle);
    if (engine == nullptr || !setImage(env, *engine, bitmap)) return nullptr;
    if (engine->Recognize(nullptr) != 0) {
        engine->Clear();
        return nullptr;
    }
    std::string words = readWords(*engine);
    engine->Clear();
    return toBytes(env, words);
}

extern "C" JNIEXPORT void JNICALL Java_org_lineageos_pcviewer_OcrNative_nativeClose(JNIEnv*, jclass, jlong handle) {
    tesseract::TessBaseAPI* engine = engineOf(handle);
    if (engine == nullptr) return;
    engine->End();
    delete engine;
}
