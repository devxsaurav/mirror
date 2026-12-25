// Thin bridge from DiscordSdk.kt to the Discord Social SDK. Every call comes from one thread,
// and the SDK only runs callbacks inside RunCallbacks(), so nothing here needs a lock.
#define DISCORDPP_IMPLEMENTATION
#include <discordpp.h>

#include <android/log.h>
#include <jni.h>

#include <memory>
#include <optional>
#include <string>

namespace {

std::unique_ptr<discordpp::Client> client;
int lastStatus = 0;
int lastError = 0;
int lastErrorDetail = 0;

// Kotlin sends UTF-8 bytes: JNI's own string encoding breaks emoji.
std::string text(JNIEnv* env, jbyteArray value) {
    if (value == nullptr) return {};
    const jsize size = env->GetArrayLength(value);
    std::string out(static_cast<size_t>(size), '\0');
    env->GetByteArrayRegion(value, 0, size, reinterpret_cast<jbyte*>(out.data()));
    return out;
}

std::optional<std::string> optionalText(JNIEnv* env, jbyteArray value) {
    auto out = text(env, value);
    if (out.empty()) return std::nullopt;
    return out;
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL Java_com_personal_mirror_tv_discord_DiscordSdk_nativeConnect(
    JNIEnv* env, jobject, jlong applicationId, jbyteArray token) {
    lastStatus = lastError = lastErrorDetail = 0;
    client = std::make_unique<discordpp::Client>();
    client->SetApplicationId(static_cast<uint64_t>(applicationId));
    client->SetStatusChangedCallback(
        [](discordpp::Client::Status status, discordpp::Client::Error error, int32_t detail) {
            lastStatus = static_cast<int>(status);
            if (error != discordpp::Client::Error::None) {
                lastError = static_cast<int>(error);
                lastErrorDetail = detail;
                __android_log_print(ANDROID_LOG_WARN, "MirrorDiscord", "connection error %d/%d",
                                    lastError, lastErrorDetail);
            }
        });
    client->UpdateToken(discordpp::AuthorizationTokenType::Bearer, text(env, token),
                        [](discordpp::ClientResult result) {
                            if (!client) return;
                            if (result.Successful()) {
                                client->Connect();
                            } else {
                                lastError = -1;
                            }
                        });
}

JNIEXPORT void JNICALL
Java_com_personal_mirror_tv_discord_DiscordSdk_nativePump(JNIEnv*, jobject) {
    discordpp::RunCallbacks();
}

JNIEXPORT jint JNICALL
Java_com_personal_mirror_tv_discord_DiscordSdk_nativeStatus(JNIEnv*, jobject) {
    return lastStatus;
}

JNIEXPORT jint JNICALL
Java_com_personal_mirror_tv_discord_DiscordSdk_nativeError(JNIEnv*, jobject) {
    return lastError == 0 ? 0 : (lastErrorDetail != 0 ? lastErrorDetail : lastError);
}

JNIEXPORT void JNICALL Java_com_personal_mirror_tv_discord_DiscordSdk_nativeUpdate(
    JNIEnv* env, jobject, jbyteArray details, jbyteArray state, jbyteArray image,
    jbyteArray imageText, jlong startMs, jlong endMs, jobjectArray buttons) {
    if (!client) return;
    discordpp::Activity activity;
    activity.SetType(discordpp::ActivityTypes::Watching);
    activity.SetDetails(optionalText(env, details));
    activity.SetState(optionalText(env, state));
    discordpp::ActivityAssets assets;
    assets.SetLargeImage(optionalText(env, image));
    assets.SetLargeText(optionalText(env, imageText));
    activity.SetAssets(assets);
    if (startMs > 0 && endMs > startMs) {
        discordpp::ActivityTimestamps timestamps;
        timestamps.SetStart(static_cast<uint64_t>(startMs));
        timestamps.SetEnd(static_cast<uint64_t>(endMs));
        activity.SetTimestamps(timestamps);
    }
    // Label, address, label, address.
    const jsize count = env->GetArrayLength(buttons);
    for (jsize i = 0; i + 1 < count; i += 2) {
        auto label = static_cast<jbyteArray>(env->GetObjectArrayElement(buttons, i));
        auto url = static_cast<jbyteArray>(env->GetObjectArrayElement(buttons, i + 1));
        discordpp::ActivityButton button;
        button.SetLabel(text(env, label));
        button.SetUrl(text(env, url));
        activity.AddButton(button);
        env->DeleteLocalRef(label);
        env->DeleteLocalRef(url);
    }
    client->UpdateRichPresence(activity, [](discordpp::ClientResult result) {
        __android_log_print(result.Successful() ? ANDROID_LOG_INFO : ANDROID_LOG_WARN,
                            "MirrorDiscord", "presence update %s",
                            result.Successful() ? "accepted" : result.Error().c_str());
    });
}

JNIEXPORT void JNICALL
Java_com_personal_mirror_tv_discord_DiscordSdk_nativeClear(JNIEnv*, jobject) {
    if (client) client->ClearRichPresence();
}

JNIEXPORT void JNICALL
Java_com_personal_mirror_tv_discord_DiscordSdk_nativeDisconnect(JNIEnv*, jobject) {
    if (!client) return;
    client->Disconnect();
    discordpp::RunCallbacks();
    client.reset();
    lastStatus = 0;
}

}  // extern "C"
