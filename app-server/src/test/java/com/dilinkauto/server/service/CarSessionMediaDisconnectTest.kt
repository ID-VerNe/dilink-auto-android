package com.dilinkauto.server.service

import android.content.ContextWrapper
import android.content.SharedPreferences
import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.DataMsg
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.MediaMetadata
import com.dilinkauto.protocol.PhoneStatus
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.server.AppIconCache
import com.dilinkauto.server.ServerApp
import com.dilinkauto.server.decoder.AudioPlayer
import com.dilinkauto.server.decoder.SurfaceWaitLogger
import com.dilinkauto.server.decoder.VideoDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class CarSessionMediaDisconnectTest {

    private class InMemoryPrefs : SharedPreferences {
        private val store = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = store
        override fun getString(key: String?, defValue: String?): String? = (store[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (store[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (store[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (store[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (store[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (store[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = store.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            override fun putString(key: String?, value: String?) = apply { pending[key!!] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { pending[key!!] = values }
            override fun putInt(key: String?, value: Int) = apply { pending[key!!] = value }
            override fun putLong(key: String?, value: Long) = apply { pending[key!!] = value }
            override fun putFloat(key: String?, value: Float) = apply { pending[key!!] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { pending[key!!] = value }
            override fun remove(key: String?) = apply { removals.add(key!!) }
            override fun clear() = apply { removals.addAll(store.keys) }
            override fun commit(): Boolean {
                flush()
                return true
            }
            override fun apply() = flush()
            private fun flush() {
                removals.forEach { store.remove(it) }
                store.putAll(pending)
            }
        }
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateInstance(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, clazz) as T
    }

    private fun setField(obj: Any, name: String, value: Any?) {
        var cls: Class<*>? = obj.javaClass
        while (cls != null) {
            try {
                val f = cls.getDeclaredField(name)
                f.isAccessible = true
                f.set(obj, value)
                return
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException(name)
    }

    private fun newCoordinator(): Triple<CarSessionCoordinator, MutableStateFlow<MediaMetadata?>, MutableStateFlow<PlaybackState?>> {
        ServerApp::class.java.getDeclaredField("iconCache").apply {
            isAccessible = true
            set(null, AppIconCache(File(System.getProperty("java.io.tmpdir"), "dilink-icon-test-media")))
        }

        val prefs = InMemoryPrefs().apply { edit().putBoolean("user_disconnected", true).commit() }
        val carPrefs = allocateInstance(CarPrefs::class.java)
        setField(carPrefs, "prefs", prefs)

        val adbTracker = allocateInstance(CarAdbTracker::class.java)
        val coordinator = allocateInstance(CarSessionCoordinator::class.java)
        val mediaMetadataFlow = MutableStateFlow<MediaMetadata?>(null)
        val playbackStateFlow = MutableStateFlow<PlaybackState?>(null)

        setField(coordinator, "scope", CoroutineScope(SupervisorJob() + Dispatchers.Default))
        setField(coordinator, "_state", MutableStateFlow(CarConnectionService.State.STREAMING))
        setField(coordinator, "_phoneName", MutableStateFlow("Pixel"))
        setField(coordinator, "_phoneTextInputSupported", MutableStateFlow(false))
        setField(coordinator, "_textInputState", MutableStateFlow(0))
        setField(coordinator, "_videoReady", MutableStateFlow(true))
        setField(coordinator, "_statusMessage", MutableStateFlow(""))
        setField(coordinator, "_mediaMetadata", mediaMetadataFlow)
        setField(coordinator, "_playbackState", playbackStateFlow)
        setField(coordinator, "logWriter", CarLogWriter("test-media") { null })
        setField(coordinator, "_foregroundApp", MutableStateFlow<String?>(null))
        setField(coordinator, "videoDecoder", VideoDecoder())
        setField(coordinator, "audioPlayer", AudioPlayer())
        setField(coordinator, "audioExecutor", newAudioExecutor())
        setField(coordinator, "appListReceiver", CarAppListReceiver(ContextWrapper(null)))
        setField(coordinator, "adbTrackerProvider", { adbTracker })
        setField(
            coordinator,
            "touchSender",
            CarTouchSender({ null }, { CarConnectionService.State.IDLE }, { _, _ -> }),
        )
        setField(coordinator, "onPhoneStatus", { _: PhoneStatus? -> })
        setField(coordinator, "updateNotification", { _: Int -> })
        setField(coordinator, "carPrefs", carPrefs)
        setField(coordinator, "teardownGuard", AtomicBoolean(false))
        setField(coordinator, "reHandshakeInFlight", false)
        setField(coordinator, "surfaceWait", SurfaceWaitLogger())
        setField(
            coordinator,
            "viewportGate",
            ViewportRehandshakeGate(
                debounceMs = 700,
                schedule = { _, _ -> ViewportRehandshakeGate.Cancelable { } },
                request = { },
                isInFlight = { false },
            ),
        )
        return Triple(coordinator, mediaMetadataFlow, playbackStateFlow)
    }

    @Test
    fun `handleDisconnect clears media state and rejects late frames from prior generation`() {
        val (coordinator, metadataFlow, playbackFlow) = newCoordinator()

        val gen1 = coordinator.advanceMediaSessionGeneration()
        val track1 = MediaMetadata("Song A", "Artist A", "Album A", 200_000L)
        val state1 = PlaybackState(PlaybackState.PLAYING, 45_000L)

        coordinator.handleDataFrame(FrameCodec.Frame(Channel.DATA, DataMsg.MEDIA_METADATA, track1.encode()), gen1)
        coordinator.handleDataFrame(FrameCodec.Frame(Channel.DATA, DataMsg.MEDIA_PLAYBACK_STATE, state1.encode()), gen1)

        assertEquals(track1, metadataFlow.value)
        assertEquals(state1, playbackFlow.value)

        // Disconnect clears both flows immediately and bumps the generation.
        coordinator.handleDisconnect()
        assertNull("mediaMetadata must be null after disconnect", metadataFlow.value)
        assertNull("playbackState must be null after disconnect", playbackFlow.value)

        // Late frames from the closing gen1 connection must be ignored.
        val lateTrack = MediaMetadata("Late Song", "Late Artist", "", 180_000L)
        val lateState = PlaybackState(PlaybackState.PLAYING, 50_000L)
        coordinator.handleDataFrame(FrameCodec.Frame(Channel.DATA, DataMsg.MEDIA_METADATA, lateTrack.encode()), gen1)
        coordinator.handleDataFrame(FrameCodec.Frame(Channel.DATA, DataMsg.MEDIA_PLAYBACK_STATE, lateState.encode()), gen1)

        assertNull("Late MEDIA_METADATA from prior generation must not repopulate state", metadataFlow.value)
        assertNull("Late MEDIA_PLAYBACK_STATE from prior generation must not repopulate state", playbackFlow.value)

        // A new session generation accepts fresh frames while still rejecting gen1.
        val gen2 = coordinator.advanceMediaSessionGeneration()
        val track2 = MediaMetadata("Song B", "Artist B", "Album B", 240_000L)
        val state2 = PlaybackState(PlaybackState.PAUSED, 12_000L)
        coordinator.handleDataFrame(FrameCodec.Frame(Channel.DATA, DataMsg.MEDIA_METADATA, track2.encode()), gen2)
        coordinator.handleDataFrame(FrameCodec.Frame(Channel.DATA, DataMsg.MEDIA_PLAYBACK_STATE, state2.encode()), gen2)

        assertEquals(track2, metadataFlow.value)
        assertEquals(state2, playbackFlow.value)

        // Another late frame from gen1 still cannot overwrite gen2.
        coordinator.handleDataFrame(FrameCodec.Frame(Channel.DATA, DataMsg.MEDIA_METADATA, lateTrack.encode()), gen1)
        assertEquals(track2, metadataFlow.value)
    }

    @Test
    fun `malformed media frames are ignored without throwing or corrupting state`() {
        val (coordinator, metadataFlow, playbackFlow) = newCoordinator()
        val gen = coordinator.advanceMediaSessionGeneration()

        coordinator.handleDataFrame(FrameCodec.Frame(Channel.DATA, DataMsg.MEDIA_METADATA, byteArrayOf(0x00, 0x10)), gen)
        coordinator.handleDataFrame(FrameCodec.Frame(Channel.DATA, DataMsg.MEDIA_PLAYBACK_STATE, byteArrayOf(0x01)), gen)

        assertNull(metadataFlow.value)
        assertNull(playbackFlow.value)
    }
}
