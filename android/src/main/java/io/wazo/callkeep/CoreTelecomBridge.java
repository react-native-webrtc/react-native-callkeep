package io.wazo.callkeep;

import androidx.annotation.Nullable;

import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.WritableArray;

/**
 * Self-managed calls through Jetpack Core-Telecom (androidx.core:core-telecom) in place of
 * VoiceConnectionService, when the app sets `coreTelecom: true` in the android options of setup().
 * The implementation is compiled only when the app sets callkeepCoreTelecom=true in its
 * gradle.properties, so RNCallKeepModule reaches it through this interface.
 *
 * It reports calls through the same local broadcasts as VoiceConnection and VoiceConnectionService,
 * so JavaScript gets the same events.
 */
public interface CoreTelecomBridge {
    String IMPLEMENTATION = "io.wazo.callkeep.coretelecom.CoreTelecomBackend";

    /** Registers the app's phone account with Telecom. */
    void register(int backwardsCompatSdkLevel);

    int callCount();

    void displayIncomingCall(String uuid, String number, @Nullable String callerName, boolean hasVideo);

    void startCall(String uuid, String number, @Nullable String callerName, boolean hasVideo);

    void answerCall(String uuid);

    /** Hangs up, as the user would: JavaScript gets endCall. */
    void endCall(String uuid);

    void rejectCall(String uuid);

    /** Reports a call ended by the remote side or the app, with reportEndCallWithUUID's reasons: no event. */
    void reportEndCall(String uuid, int reason);

    void endAllCalls();

    void setOnHold(String uuid, boolean hold);

    void setActive(String uuid);

    void setMuted(String uuid, boolean muted);

    /** Resolves the promise, when there is one, with true once Telecom has switched the route. */
    void setAudioRoute(String uuid, String route, @Nullable Promise promise);

    /** The routes of the current call, or null without a call. */
    @Nullable
    WritableArray getAudioRoutes();

    /** Sends the events kept while RNCallKeepModule wasn't listening yet. */
    void flushPendingEvents();
}
