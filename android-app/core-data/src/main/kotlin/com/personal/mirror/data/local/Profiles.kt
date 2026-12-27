package com.personal.mirror.data.local

import java.text.Normalizer
import java.util.concurrent.CopyOnWriteArrayList

/** Everything a picker may show about a viewer. */
data class Profile(
    val id: String,
    val name: String,
    val avatarId: String,
    val isLocked: Boolean,
    /** Opt-in for activity sharing (Discord). Off for new profiles. */
    val shareActivity: Boolean,
)

/** A verified viewer session. Capture it when work starts so late results stay with their owner. */
class ProfileSession internal constructor(
    val profileId: String,
    internal val generation: Long,
) {
    internal companion object {
        /** Captured before startup finished: resolves to the profile startup activates, if any. */
        val PENDING = ProfileSession("", -1)

        /** Captured while nobody was unlocked: every operation is dropped. */
        val NONE = ProfileSession("", -2)
    }
}

data class ProfileWithRecovery(val profile: Profile, val recoveryCode: String?)

sealed interface ProfileResult<out T> {
    data class Success<T>(val value: T) : ProfileResult<T>
    data class Throttled(val retryAfterMs: Long) : ProfileResult<Nothing>
    data object WrongPin : ProfileResult<Nothing>
    data object InvalidName : ProfileResult<Nothing>
    data object DuplicateName : ProfileResult<Nothing>
    data object InvalidPin : ProfileResult<Nothing>
    data object InvalidAvatar : ProfileResult<Nothing>
    data object LastProfile : ProfileResult<Nothing>
    data object NotFound : ProfileResult<Nothing>
    data object Superseded : ProfileResult<Nothing>
}

/** Bundled ids match `R.drawable.avatar_<id>`; a custom avatar is its own JPEG data URL. */
object ProfileAvatars {
    const val DEFAULT = "fox"
    const val MAX_CUSTOM_LENGTH = 128 * 1024
    val ALL: List<String> = listOf(
        "fox", "owl", "cat", "bear",
        "planet", "rocket", "moon", "alien",
        "popcorn", "camera", "ticket", "glasses",
    )
    val SUGGESTED_NAMES: List<String> = listOf("Me", "Family", "Guest", "Movie Night", "Weekend")
    private const val CUSTOM_PREFIX = "data:image/jpeg;base64,"

    fun isCustom(avatarId: String): Boolean = avatarId.startsWith(CUSTOM_PREFIX)

    fun isValid(avatarId: String): Boolean = avatarId in ALL ||
        isCustom(avatarId) && avatarId.length in (CUSTOM_PREFIX.length + 1)..MAX_CUSTOM_LENGTH &&
        avatarId.drop(CUSTOM_PREFIX.length).all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
}

internal fun cleanProfileName(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFC).trim { it.isWhitespace() || Character.isSpaceChar(it) }

internal fun profileNameKey(name: String): String = cleanProfileName(name).uppercase().lowercase()

internal data class ProfileRecord(
    val id: String,
    val name: String,
    val avatarId: String,
    val createdAt: Long,
    /** The profile that inherited the pre-profiles library and settings. */
    val original: Boolean = false,
    val shareActivity: Boolean = false,
    val pinVerifier: String? = null,
    val recoveryVerifier: String? = null,
    val failedAttempts: Int = 0,
    val retryAfter: Long = 0,
) {
    fun toProfile() = Profile(id, name, avatarId, pinVerifier != null, shareActivity)
}

internal interface ProfileStore {
    fun profiles(): List<ProfileRecord>
    fun saveProfile(record: ProfileRecord)

    /** Removes the profile and every personal row it owns. */
    fun deleteProfile(id: String)
    fun lastSelectedId(): String?
    fun setLastSelectedId(id: String)

    /** Scopes direct database reads (widgets) to the unlocked viewer, or to nobody. */
    fun bindActive(id: String?)
    fun library(profileId: String): LocalDataStore
}

/** Adapts a single unpartitioned store into a one-profile library. */
internal class SingleProfileStore(private val data: LocalDataStore) : ProfileStore {
    private val main = ProfileRecord("main", "Main", ProfileAvatars.DEFAULT, 0, original = true)
    override fun profiles() = listOf(main)
    override fun saveProfile(record: ProfileRecord) = throw UnsupportedOperationException()
    override fun deleteProfile(id: String) = throw UnsupportedOperationException()
    override fun lastSelectedId(): String? = null
    override fun setLastSelectedId(id: String) = Unit
    override fun bindActive(id: String?) = Unit
    override fun library(profileId: String) = data
}

/**
 * Tells preference stores which viewer is active. Until [bind] is first called they keep the
 * legacy unscoped keys; a null id afterwards means locked (defaults only, writes ignored).
 */
internal object ProfileScope {
    data class State(val bound: Boolean, val profileId: String?, val original: Boolean) {
        val prefix: String get() = if (!bound) "" else prefixFor(profileId ?: "~locked")
        val locked: Boolean get() = bound && profileId == null
    }

    interface Listener {
        fun onProfileChanged(state: State)
        fun onProfileDeleted(profileId: String)
    }

    @Volatile
    var state = State(bound = false, profileId = null, original = false)
        private set
    private val listeners = CopyOnWriteArrayList<Listener>()

    fun prefixFor(profileId: String) = "p.$profileId."

    fun register(listener: Listener) {
        listeners.add(listener)
        if (state.bound) listener.onProfileChanged(state)
    }

    fun bind(profileId: String?, original: Boolean) {
        state = State(true, profileId, original)
        listeners.forEach { it.onProfileChanged(state) }
    }

    fun deleted(profileId: String) = listeners.forEach { it.onProfileDeleted(profileId) }

    fun reset() {
        state = State(bound = false, profileId = null, original = false)
        listeners.clear()
    }
}
