#include <jni.h>

#include "command/command.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <filesystem>
#include <iostream>
#include <mutex>
#include <optional>
#include <sstream>
#include <streambuf>
#include <string>
#include <thread>

namespace {

class BlockingInputBuffer final : public std::streambuf
{
public:
    void push(const std::string &text)
    {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            for (char ch : text)
                characters_.push_back(ch);
        }
        changed_.notify_all();
    }

protected:
    int_type underflow() override
    {
        std::unique_lock<std::mutex> lock(mutex_);
        changed_.wait(lock, [this] { return !characters_.empty(); });
        return traits_type::to_int_type(characters_.front());
    }

    int_type uflow() override
    {
        std::unique_lock<std::mutex> lock(mutex_);
        changed_.wait(lock, [this] { return !characters_.empty(); });
        char ch = characters_.front();
        characters_.pop_front();
        return traits_type::to_int_type(ch);
    }

    std::streamsize xsgetn(char *destination, std::streamsize count) override
    {
        std::streamsize copied = 0;
        while (copied < count) {
            int_type next = uflow();
            if (traits_type::eq_int_type(next, traits_type::eof()))
                break;
            destination[copied++] = traits_type::to_char_type(next);
        }
        return copied;
    }

private:
    std::mutex mutex_;
    std::condition_variable changed_;
    std::deque<char> characters_;
};

class LineOutputBuffer final : public std::streambuf
{
public:
    std::optional<std::string> waitForLine(std::chrono::milliseconds timeout)
    {
        std::unique_lock<std::mutex> lock(queueMutex_);
        if (!lineAvailable_.wait_for(lock, timeout, [this] { return !lines_.empty(); }))
            return std::nullopt;

        std::string line = std::move(lines_.front());
        lines_.pop_front();
        return line;
    }

protected:
    int_type overflow(int_type value) override
    {
        if (traits_type::eq_int_type(value, traits_type::eof()))
            return traits_type::not_eof(value);

        const char ch = traits_type::to_char_type(value);
        append(&ch, 1);
        return value;
    }

    std::streamsize xsputn(const char *source, std::streamsize count) override
    {
        append(source, count);
        return count;
    }

    int sync() override
    {
        std::lock_guard<std::mutex> lock(pendingMutex_);
        if (!pending_.empty())
            publishPending();
        return 0;
    }

private:
    void append(const char *source, std::streamsize count)
    {
        std::lock_guard<std::mutex> lock(pendingMutex_);
        for (std::streamsize i = 0; i < count; ++i) {
            if (source[i] == '\n')
                publishPending();
            else if (source[i] != '\r')
                pending_.push_back(source[i]);
        }
    }

    void publishPending()
    {
        {
            std::lock_guard<std::mutex> lock(queueMutex_);
            lines_.push_back(std::move(pending_));
            pending_.clear();
        }
        lineAvailable_.notify_one();
    }

    std::mutex pendingMutex_;
    std::string pending_;
    std::mutex queueMutex_;
    std::condition_variable lineAvailable_;
    std::deque<std::string> lines_;
};

BlockingInputBuffer inputBuffer;
LineOutputBuffer outputBuffer;
std::mutex initializationMutex;
std::mutex searchMutex;
std::thread protocolThread;
bool streamsInstalled = false;
bool engineInitialized = false;
std::atomic_uint64_t cancellationGeneration {0};

std::string toUtf8(JNIEnv *env, jstring value)
{
    if (value == nullptr)
        return {};

    const char *characters = env->GetStringUTFChars(value, nullptr);
    if (characters == nullptr)
        return {};

    std::string result(characters);
    env->ReleaseStringUTFChars(value, characters);
    return result;
}

bool parseCoordinate(const std::string &line, int &x, int &y)
{
    std::istringstream input(line);
    char comma = '\0';
    std::string extra;
    if (!(input >> x >> comma >> y) || comma != ',' || (input >> extra))
        return false;

    return x >= 0 && x < 15 && y >= 0 && y < 15;
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_mistygomoku_auto_NativeEngine_nativeInitialize(JNIEnv *env,
                                                         jobject,
                                                         jstring engineDirectory)
{
    std::lock_guard<std::mutex> lock(initializationMutex);
    if (engineInitialized)
        return JNI_TRUE;

    const std::string directoryText = toUtf8(env, engineDirectory);
    if (directoryText.empty())
        return JNI_FALSE;

    if (!streamsInstalled) {
        std::cin.clear();
        std::cout.clear();
        std::cerr.clear();
        std::cin.rdbuf(&inputBuffer);
        std::cout.rdbuf(&outputBuffer);
        std::cerr.rdbuf(&outputBuffer);
        streamsInstalled = true;
    }

    const std::filesystem::path directory(directoryText);
    Command::CommandLine::binaryDirectory = directory;
    Command::configPath = directory / "config.toml";
    Command::allowInternalConfig = false;

    if (!Command::loadConfig())
        return JNI_FALSE;

    protocolThread = std::thread([] { Command::gomocupLoop(); });
    inputBuffer.push("START 15\n");
    engineInitialized = true;
    return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mistygomoku_auto_NativeEngine_nativeSearch(JNIEnv *env,
                                                     jobject,
                                                     jintArray cells,
                                                     jint playerStone,
                                                     jint thinkSeconds,
                                                     jint threadCount,
                                                     jint hashMegabytes)
{
    std::lock_guard<std::mutex> lock(searchMutex);
    if (!engineInitialized || cells == nullptr || env->GetArrayLength(cells) != 225)
        return nullptr;

    jint board[225];
    env->GetIntArrayRegion(cells, 0, 225, board);
    if (env->ExceptionCheck())
        return nullptr;

    const int boundedSeconds = std::clamp(static_cast<int>(thinkSeconds), 1, 25);
    const int boundedThreads = std::clamp(static_cast<int>(threadCount), 1, 8);
    const int boundedHashMb = std::clamp(static_cast<int>(hashMegabytes), 128, 1024);
    const uint64_t searchGeneration = cancellationGeneration.load();

    while (outputBuffer.waitForLine(std::chrono::milliseconds(0)).has_value()) {
    }

    std::ostringstream commands;
    commands << "INFO RULE 0\n";
    commands << "INFO THREAD_NUM " << boundedThreads << '\n';
    // Match gomocalc.com's full-strength freestyle analysis settings.
    commands << "INFO CAUTION_FACTOR 3\n";
    commands << "INFO STRENGTH 100\n";
    commands << "INFO TIMEOUT_TURN " << boundedSeconds * 1000 << '\n';
    commands << "INFO TIMEOUT_MATCH 0\n";
    commands << "INFO TIME_LEFT 2147483647\n";
    commands << "INFO MAX_DEPTH 100\n";
    commands << "INFO MAX_NODE 0\n";
    commands << "INFO MAX_MEMORY "
             << static_cast<int64_t>(boundedHashMb) * 1024 * 1024 << '\n';
    commands << "INFO SHOW_DETAIL 0\n";
    commands << "INFO PONDERING 0\n";
    commands << "INFO SWAPABLE 0\n";
    commands << "BOARD\n";

    for (int y = 0; y < 15; ++y) {
        for (int x = 0; x < 15; ++x) {
            const int stone = board[y * 15 + x];
            if (stone == playerStone)
                commands << x << ',' << y << ",1\n";
            else if (stone == 1 || stone == 2)
                commands << x << ',' << y << ",2\n";
        }
    }
    commands << "DONE\n";
    // YXNBEST is the same best-move request used by gomocalc.com.
    commands << "YXNBEST 1\n";
    inputBuffer.push(commands.str());

    if (cancellationGeneration.load() != searchGeneration)
        inputBuffer.push("STOP\n");

    auto deadline = std::chrono::steady_clock::now()
                    + std::chrono::seconds(boundedSeconds + 15);
    while (std::chrono::steady_clock::now() < deadline) {
        if (cancellationGeneration.load() != searchGeneration) {
            deadline = std::min(deadline,
                                std::chrono::steady_clock::now() + std::chrono::seconds(2));
        }

        const auto remaining = std::chrono::duration_cast<std::chrono::milliseconds>(
            deadline - std::chrono::steady_clock::now());
        auto line = outputBuffer.waitForLine(remaining);
        if (!line)
            break;

        int x = -1;
        int y = -1;
        if (parseCoordinate(*line, x, y)) {
            if (cancellationGeneration.load() != searchGeneration)
                return nullptr;
            const std::string result = std::to_string(x) + "," + std::to_string(y);
            return env->NewStringUTF(result.c_str());
        }
    }

    return nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_mistygomoku_auto_NativeEngine_nativeStop(JNIEnv *, jobject)
{
    cancellationGeneration.fetch_add(1);
    if (engineInitialized)
        inputBuffer.push("STOP\n");
}
