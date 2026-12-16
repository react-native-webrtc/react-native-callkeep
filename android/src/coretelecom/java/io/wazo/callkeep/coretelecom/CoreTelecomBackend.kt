package io.wazo.callkeep.coretelecom

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlResult
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallsManager
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.WritableArray
import io.wazo.callkeep.Constants.ACTION_ANSWER_CALL
import io.wazo.callkeep.Constants.ACTION_AUDIO_SESSION
import io.wazo.callkeep.Constants.ACTION_DID_CHANGE_AUDIO_ROUTE
import io.wazo.callkeep.Constants.ACTION_DID_DISPLAY_INCOMING_CALL
import io.wazo.callkeep.Constants.ACTION_END_CALL
import io.wazo.callkeep.Constants.ACTION_HOLD_CALL
import io.wazo.callkeep.Constants.ACTION_MUTE_CALL
import io.wazo.callkeep.Constants.ACTION_ONGOING_CALL
import io.wazo.callkeep.Constants.ACTION_ON_CREATE_CONNECTION_FAILED
import io.wazo.callkeep.Constants.ACTION_ON_CREATE_OUTGOING_CONNECTION_FAILED
import io.wazo.callkeep.Constants.ACTION_SHOW_INCOMING_CALL_UI
import io.wazo.callkeep.Constants.ACTION_UNHOLD_CALL
import io.wazo.callkeep.Constants.ACTION_UNMUTE_CALL
import io.wazo.callkeep.Constants.EXTRA_CALLER_NAME
import io.wazo.callkeep.Constants.EXTRA_CALL_NUMBER
import io.wazo.callkeep.Constants.EXTRA_CALL_UUID
import io.wazo.callkeep.Constants.EXTRA_HAS_VIDEO
import io.wazo.callkeep.CoreTelecomBridge
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * Self-managed calls through Jetpack Core-Telecom: see [CoreTelecomBridge]. Every call's state is
 * read and changed on the main thread.
 */
@RequiresApi(Build.VERSION_CODES.O)
class CoreTelecomBackend(context: Context) : CoreTelecomBridge {
    private val context: Context = context.applicationContext
    private val callsManager = CallsManager(this.context)
    // The executor's dispatcher, as Dispatchers.Main needs kotlinx-coroutines-android.
    private val main = ContextCompat.getMainExecutor(this.context).asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val calls = ConcurrentHashMap<String, Call>()
    // addCall refuses a call while another one is being set up: they are set up one at a time.
    private val setupLock = Mutex()
    // Events sent while RNCallKeepModule wasn't listening, as VoiceConnectionService keeps them.
    private val pendingEvents = ArrayList<Pair<String, HashMap<String, String?>>>()

    private class Call(val attributes: HashMap<String, String?>, val video: Boolean) {
        var control: CallControlScope? = null
        var collectors: Job? = null
        var answered = false
        var held = false
        var muted = false
        var telecomMuted: Boolean? = null
        var ended = false
        // An end asked for before Telecom added the call.
        var pendingEnd: DisconnectCause? = null
        @Volatile var endpoints: List<CallEndpointCompat> = emptyList()
        @Volatile var endpoint: CallEndpointCompat? = null
    }

    @SuppressLint("MissingPermission") // MANAGE_OWN_CALLS comes with Core-Telecom's manifest.
    override fun register(backwardsCompatSdkLevel: Int) {
        val capabilities =
            CallsManager.CAPABILITY_BASELINE or CallsManager.CAPABILITY_SUPPORTS_VIDEO_CALLING
        if (backwardsCompatSdkLevel > 0) {
            callsManager.registerAppWithTelecom(capabilities, backwardsCompatSdkLevel)
        } else {
            callsManager.registerAppWithTelecom(capabilities)
        }
        Log.d(TAG, "[CoreTelecomBackend] registered, backwardsCompatSdkLevel: $backwardsCompatSdkLevel")
    }

    override fun callCount(): Int = calls.size

    override fun displayIncomingCall(uuid: String, number: String, callerName: String?, hasVideo: Boolean) =
        addCall(uuid, number, callerName, hasVideo, CallAttributesCompat.DIRECTION_INCOMING)

    override fun startCall(uuid: String, number: String, callerName: String?, hasVideo: Boolean) =
        addCall(uuid, number, callerName, hasVideo, CallAttributesCompat.DIRECTION_OUTGOING)

    @SuppressLint("MissingPermission")
    private fun addCall(uuid: String, number: String, callerName: String?, video: Boolean, direction: Int) {
        val attributes = hashMapOf(
            EXTRA_CALL_UUID to uuid,
            EXTRA_CALL_NUMBER to number,
            EXTRA_CALLER_NAME to callerName,
            EXTRA_HAS_VIDEO to video.toString(),
        )
        val call = Call(attributes, video)
        if (calls.putIfAbsent(uuid, call) != null) {
            Log.w(TAG, "[CoreTelecomBackend] addCall ignored, there is already a call with UUID $uuid")
            return
        }
        val incoming = direction == CallAttributesCompat.DIRECTION_INCOMING
        val callAttributes = CallAttributesCompat(
            displayName = if (callerName.isNullOrEmpty()) number else callerName,
            address = Uri.fromParts(PhoneAccount.SCHEME_TEL, number, null),
            direction = direction,
            callType = callType(video),
        )
        Log.d(TAG, "[CoreTelecomBackend] addCall, uuid: $uuid, incoming: $incoming")

        scope.launch {
            setupLock.lock()
            var added = false
            try {
                // addCall returns once the call has ended. Telecom's callbacks may run on other
                // threads, and must return within 5 seconds.
                callsManager.addCall(
                    callAttributes,
                    onAnswer = { _ -> withContext(main) { onTelecomAnswer(call) } },
                    onDisconnect = { _ -> withContext(main) { onTelecomDisconnect(call) } },
                    onSetActive = { withContext(main) { onTelecomSetActive(call) } },
                    onSetInactive = { withContext(main) { onTelecomSetInactive(call) } },
                ) {
                    added = true
                    setupLock.unlock()
                    onAdded(call, this, incoming)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "[CoreTelecomBackend] addCall failed, uuid: $uuid", e)
                if (!added) {
                    send(
                        if (incoming) ACTION_ON_CREATE_CONNECTION_FAILED
                        else ACTION_ON_CREATE_OUTGOING_CONNECTION_FAILED,
                        attributes,
                    )
                }
            } finally {
                if (!added) {
                    setupLock.unlock()
                }
                call.collectors?.cancel()
                calls.remove(uuid)
                if (added && !call.ended) {
                    // Ended without a request from the app or from Telecom's onDisconnect.
                    call.ended = true
                    send(ACTION_END_CALL, attributes)
                }
                Log.d(TAG, "[CoreTelecomBackend] call removed, uuid: $uuid")
            }
        }
    }

    private fun onAdded(call: Call, control: CallControlScope, incoming: Boolean) {
        call.control = control
        // Collected in this class's scope, not the call's: Core-Telecom 1.1.0 doesn't close these
        // flows when the call ends, and coroutines of the call's scope would keep addCall waiting.
        call.collectors = scope.launch {
            launch { control.availableEndpoints.collect { call.endpoints = it } }
            launch { control.currentCallEndpoint.collect { onEndpoint(call, it) } }
            launch { control.isMuted.collect { onTelecomMute(call, it) } }
        }

        val pendingEnd = call.pendingEnd
        if (pendingEnd != null) {
            scope.launch { disconnect(call, control, pendingEnd) }
            return
        }
        if (incoming) {
            send(ACTION_DID_DISPLAY_INCOMING_CALL, call.attributes)
            // Self-managed: the app shows its own incoming call screen.
            send(ACTION_SHOW_INCOMING_CALL_UI, call.attributes)
        } else {
            send(ACTION_ONGOING_CALL, call.attributes)
            send(ACTION_AUDIO_SESSION, call.attributes)
        }
    }

    // Telecom's requests, for another surface: a watch, a car, a headset button, the system.

    private fun onTelecomAnswer(call: Call) {
        // Telecom sets the call active once this returns.
        if (call.answered) return
        call.answered = true
        send(ACTION_ANSWER_CALL, call.attributes)
        send(ACTION_AUDIO_SESSION, call.attributes)
    }

    private fun onTelecomDisconnect(call: Call) {
        if (call.ended) return
        call.ended = true
        send(ACTION_END_CALL, call.attributes)
    }

    private fun onTelecomSetActive(call: Call) {
        if (!call.held) return
        call.held = false
        send(ACTION_UNHOLD_CALL, call.attributes)
    }

    private fun onTelecomSetInactive(call: Call) {
        if (call.held) return
        call.held = true
        send(ACTION_HOLD_CALL, call.attributes)
    }

    private fun onTelecomMute(call: Call, muted: Boolean) {
        val previous = call.telecomMuted
        call.telecomMuted = muted
        // The first value is the state the call starts in: only a muted microphone is news.
        if (previous == muted || (previous == null && !muted)) return
        setMutedState(call, muted)
    }

    private fun onEndpoint(call: Call, endpoint: CallEndpointCompat) {
        // Telecom repeats the route on some changes, such as answering or holding.
        if (endpoint.identifier == call.endpoint?.identifier) return
        call.endpoint = endpoint
        call.attributes["output"] = routeName(endpoint.type)
        send(ACTION_DID_CHANGE_AUDIO_ROUTE, call.attributes)
    }

    // The app's requests.

    override fun answerCall(uuid: String) = withCall(uuid, "answerCall") { call, control ->
        if (call.answered) return@withCall
        call.answered = true
        when (val result = control.answer(callType(call.video))) {
            is CallControlResult.Success -> {
                send(ACTION_ANSWER_CALL, call.attributes)
                send(ACTION_AUDIO_SESSION, call.attributes)
            }
            is CallControlResult.Error -> {
                call.answered = false
                Log.w(TAG, "[CoreTelecomBackend] answer refused, uuid: $uuid, error: ${result.errorCode}")
            }
        }
    }

    override fun endCall(uuid: String) = end(uuid, DisconnectCause(DisconnectCause.LOCAL), true)

    override fun rejectCall(uuid: String) = end(uuid, DisconnectCause(DisconnectCause.REJECTED), true)

    override fun reportEndCall(uuid: String, reason: Int) = end(uuid, disconnectCause(reason), false)

    override fun endAllCalls() {
        for (uuid in calls.keys) {
            endCall(uuid)
        }
    }

    private fun end(uuid: String, cause: DisconnectCause, notify: Boolean) {
        scope.launch {
            val call = calls[uuid]
            if (call == null) {
                Log.w(TAG, "[CoreTelecomBackend] end ignored because no call found, uuid: $uuid")
                return@launch
            }
            if (call.ended) return@launch
            call.ended = true
            if (notify) {
                send(ACTION_END_CALL, call.attributes)
            }
            val control = call.control
            if (control == null) {
                call.pendingEnd = cause
            } else {
                disconnect(call, control, cause)
            }
        }
    }

    private suspend fun disconnect(call: Call, control: CallControlScope, cause: DisconnectCause) {
        val result = control.disconnect(cause)
        if (result is CallControlResult.Error) {
            Log.w(TAG, "[CoreTelecomBackend] disconnect refused, uuid: ${call.attributes[EXTRA_CALL_UUID]}, error: ${result.errorCode}")
        }
    }

    override fun setOnHold(uuid: String, hold: Boolean) = withCall(uuid, "setOnHold") { call, control ->
        val result = if (hold) control.setInactive() else control.setActive()
        if (result is CallControlResult.Error) {
            Log.w(TAG, "[CoreTelecomBackend] setOnHold($hold) refused, uuid: $uuid, error: ${result.errorCode}")
            return@withCall
        }
        if (call.held != hold) {
            call.held = hold
            send(if (hold) ACTION_HOLD_CALL else ACTION_UNHOLD_CALL, call.attributes)
        }
    }

    override fun setActive(uuid: String) = withCall(uuid, "setActive") { call, control ->
        val result = control.setActive()
        if (result is CallControlResult.Error) {
            Log.w(TAG, "[CoreTelecomBackend] setActive refused, uuid: $uuid, error: ${result.errorCode}")
            return@withCall
        }
        call.held = false
    }

    override fun setMuted(uuid: String, muted: Boolean) = withCall(uuid, "setMuted") { call, _ ->
        // As with VoiceConnectionService, the app mutes its own media: CallKeep reports the change.
        setMutedState(call, muted)
    }

    private fun setMutedState(call: Call, muted: Boolean) {
        if (call.muted == muted) return
        call.muted = muted
        send(if (muted) ACTION_MUTE_CALL else ACTION_UNMUTE_CALL, call.attributes)
    }

    override fun setAudioRoute(uuid: String, route: String, promise: Promise?) {
        scope.launch {
            val call = calls[uuid]
            val control = call?.control
            if (call == null || control == null) {
                promise?.reject("SetAudioRoute", "No call found with UUID $uuid")
                return@launch
            }
            val types = when (route) {
                "Bluetooth" -> listOf(CallEndpointCompat.TYPE_BLUETOOTH)
                "Headset" -> listOf(CallEndpointCompat.TYPE_WIRED_HEADSET)
                "Speaker" -> listOf(CallEndpointCompat.TYPE_SPEAKER)
                // As CallAudioState.ROUTE_WIRED_OR_EARPIECE.
                else -> listOf(CallEndpointCompat.TYPE_WIRED_HEADSET, CallEndpointCompat.TYPE_EARPIECE)
            }
            val endpoint = types.firstNotNullOfOrNull { type -> call.endpoints.firstOrNull { it.type == type } }
            if (endpoint == null) {
                promise?.reject("SetAudioRoute", "The call has no $route audio route")
                return@launch
            }
            when (val result = control.requestEndpointChange(endpoint)) {
                is CallControlResult.Success -> promise?.resolve(true)
                is CallControlResult.Error ->
                    promise?.reject("SetAudioRoute", "Telecom refused the $route audio route (error ${result.errorCode})")
            }
        }
    }

    override fun getAudioRoutes(): WritableArray? {
        val call = calls.values.firstOrNull { it.endpoints.isNotEmpty() } ?: return null
        val selected = call.endpoint?.identifier
        val routes = Arguments.createArray()
        val types = HashSet<String>()
        for (endpoint in call.endpoints) {
            val type = routeType(endpoint.type) ?: continue
            if (!types.add(type)) continue
            val route = Arguments.createMap()
            route.putString("name", type)
            route.putString("type", type)
            if (endpoint.identifier == selected) {
                route.putBoolean("selected", true)
            }
            routes.pushMap(route)
        }
        return routes
    }

    override fun flushPendingEvents() {
        scope.launch {
            val events = synchronized(pendingEvents) {
                ArrayList(pendingEvents).also { pendingEvents.clear() }
            }
            for ((action, attributes) in events) {
                if (!broadcast(action, attributes)) {
                    synchronized(pendingEvents) { pendingEvents.add(action to attributes) }
                }
            }
        }
    }

    private fun withCall(
        uuid: String,
        action: String,
        block: suspend (Call, CallControlScope) -> Unit,
    ) {
        scope.launch {
            val call = calls[uuid]
            val control = call?.control
            if (call == null || control == null) {
                Log.w(TAG, "[CoreTelecomBackend] $action ignored because no call found, uuid: $uuid")
                return@launch
            }
            block(call, control)
        }
    }

    // The same broadcast as VoiceConnection's, with a copy of the attributes: an in-process
    // broadcast doesn't copy its extras, and the call's attributes change.
    private fun send(action: String, attributes: HashMap<String, String?>) {
        val copy = HashMap(attributes)
        if (!broadcast(action, copy)) {
            synchronized(pendingEvents) { pendingEvents.add(action to copy) }
        }
    }

    private fun broadcast(action: String, attributes: HashMap<String, String?>): Boolean {
        val intent = Intent(action)
        intent.putExtras(Bundle().apply { putSerializable("attributeMap", attributes) })
        return LocalBroadcastManager.getInstance(context).sendBroadcast(intent)
    }

    private companion object {
        const val TAG = "RNCallKeep"

        fun callType(video: Boolean) =
            if (video) CallAttributesCompat.CALL_TYPE_VIDEO_CALL else CallAttributesCompat.CALL_TYPE_AUDIO_CALL

        // reportEndCallWithUUID's reasons. disconnect() takes LOCAL, REMOTE, REJECTED, MISSED and
        // ERROR, which Core-Telecom turns into LOCAL on SDK 37 and earlier.
        fun disconnectCause(reason: Int) = DisconnectCause(
            when (reason) {
                1 -> DisconnectCause.ERROR // FAILED
                2, 4 -> DisconnectCause.REMOTE // REMOTE_ENDED, ANSWERED_ELSEWHERE
                3, 6 -> DisconnectCause.MISSED // UNANSWERED, MISSED
                else -> DisconnectCause.LOCAL
            }
        )

        // The names CallAudioState.audioRouteToString gives, as VoiceConnection reports them.
        fun routeName(type: Int) = when (type) {
            CallEndpointCompat.TYPE_EARPIECE -> "EARPIECE"
            CallEndpointCompat.TYPE_BLUETOOTH -> "BLUETOOTH"
            CallEndpointCompat.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
            CallEndpointCompat.TYPE_SPEAKER -> "SPEAKER"
            CallEndpointCompat.TYPE_STREAMING -> "STREAMING"
            else -> "UNKNOWN"
        }

        // The types getAudioRoutes lists and setAudioRoute takes.
        fun routeType(type: Int) = when (type) {
            CallEndpointCompat.TYPE_EARPIECE -> "Phone"
            CallEndpointCompat.TYPE_BLUETOOTH -> "Bluetooth"
            CallEndpointCompat.TYPE_WIRED_HEADSET -> "Headset"
            CallEndpointCompat.TYPE_SPEAKER -> "Speaker"
            else -> null
        }
    }
}
