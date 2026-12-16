/*
 * Copyright (c) 2016-2026 The CallKeep Authors (see the AUTHORS file)
 * SPDX-License-Identifier: ISC, MIT
 *
 * Permission to use, copy, modify, and distribute this software for any
 * purpose with or without fee is hereby granted, provided that the above
 * copyright notice and this permission notice appear in all copies.
 *
 * THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
 * WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
 * MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
 * ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
 * WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
 * ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
 * OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
 */

package io.wazo.callkeep;
import com.facebook.react.bridge.LifecycleEventListener;
import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Icon;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import android.telecom.CallAudioState;
import android.telecom.Connection;
import android.telecom.DisconnectCause;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.telephony.TelephonyCallback;
import android.telephony.PhoneStateListener;
import android.util.Log;

import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.Dynamic;
import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactMethod;
import com.facebook.react.bridge.ReadableArray;
import com.facebook.react.bridge.ReadableMap;
import com.facebook.react.bridge.WritableArray;
import com.facebook.react.bridge.UiThreadUtil;
import com.facebook.react.bridge.WritableMap;
import com.facebook.react.bridge.WritableNativeMap;
import com.facebook.react.HeadlessJsTaskService;
import com.facebook.react.modules.core.DeviceEventManagerModule.RCTDeviceEventEmitter;
import com.facebook.react.modules.permissions.PermissionsModule;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ResourceBundle;

import org.json.JSONObject;
import org.json.JSONException;

import static androidx.core.app.ActivityCompat.requestPermissions;

import static io.wazo.callkeep.Constants.EXTRA_CALLER_NAME;
import static io.wazo.callkeep.Constants.EXTRA_CALL_UUID;
import static io.wazo.callkeep.Constants.EXTRA_CALL_NUMBER;
import static io.wazo.callkeep.Constants.EXTRA_HAS_VIDEO;
import static io.wazo.callkeep.Constants.EXTRA_SELF_MANAGED;
import static io.wazo.callkeep.Constants.EXTRA_PAYLOAD;
import static io.wazo.callkeep.Constants.ACTION_END_CALL;
import static io.wazo.callkeep.Constants.ACTION_ANSWER_CALL;
import static io.wazo.callkeep.Constants.ACTION_MUTE_CALL;
import static io.wazo.callkeep.Constants.ACTION_UNMUTE_CALL;
import static io.wazo.callkeep.Constants.ACTION_DTMF_TONE;
import static io.wazo.callkeep.Constants.ACTION_HOLD_CALL;
import static io.wazo.callkeep.Constants.ACTION_UNHOLD_CALL;
import static io.wazo.callkeep.Constants.ACTION_ONGOING_CALL;
import static io.wazo.callkeep.Constants.ACTION_AUDIO_SESSION;
import static io.wazo.callkeep.Constants.ACTION_CHECK_REACHABILITY;
import static io.wazo.callkeep.Constants.ACTION_WAKE_APP;
import static io.wazo.callkeep.Constants.ACTION_SHOW_INCOMING_CALL_UI;
import static io.wazo.callkeep.Constants.ACTION_ON_SILENCE_INCOMING_CALL;
import static io.wazo.callkeep.Constants.ACTION_ON_CREATE_CONNECTION_FAILED;
import static io.wazo.callkeep.Constants.ACTION_ON_CREATE_OUTGOING_CONNECTION_FAILED;
import static io.wazo.callkeep.Constants.ACTION_DID_CHANGE_AUDIO_ROUTE;
import static io.wazo.callkeep.Constants.ACTION_DID_DISPLAY_INCOMING_CALL;

// @see https://github.com/kbagchiGWC/voice-quickstart-android/blob/9a2aff7fbe0d0a5ae9457b48e9ad408740dfb968/exampleConnectionService/src/main/java/com/twilio/voice/examples/connectionservice/VoiceConnectionServiceActivity.java
public class RNCallKeepModule extends ReactContextBaseJavaModule implements LifecycleEventListener {
    public static final int REQUEST_READ_PHONE_STATE = 1337;
    public static final int REQUEST_REGISTER_CALL_PROVIDER = 394859;

    public static RNCallKeepModule instance = null;

    private static final String E_ACTIVITY_DOES_NOT_EXIST = "E_ACTIVITY_DOES_NOT_EXIST";
    private static final String REACT_NATIVE_MODULE_NAME = "RNCallKeep";
    private static String[] permissions = {
        Build.VERSION.SDK_INT < 30 ? Manifest.permission.READ_PHONE_STATE : Manifest.permission.READ_PHONE_NUMBERS,
        Manifest.permission.CALL_PHONE,
        Manifest.permission.RECORD_AUDIO
    };

    private static final String TAG = "RNCallKeep";
    private static TelecomManager telecomManager;
    private HandlerThread handlerThread;
    private LegacyCallStateListener legacyCallStateListener;
    private CallStateListener callStateListener;
    private static TelephonyManager telephonyManager;
    private static Promise hasPhoneAccountPromise;
    private ReactApplicationContext reactContext;
    public static PhoneAccountHandle handle;
    private boolean isReceiverRegistered = false;
    private VoiceBroadcastReceiver voiceBroadcastReceiver;
    private static WritableMap _settings;
    // WritableNativeArray caches its Java-side contents on the first read.
    // Keep the mutable queue in Java and create a fresh native snapshot for
    // each bridge delivery (including repeated getInitialEvents calls).
    private final List<Map<String, Object>> delayedEvents = new ArrayList<>();
    private boolean hasListeners = false;
    private boolean hasActiveCall = false;
    // Payloads of incoming calls, by call UUID, until Telecom creates the call and
    // didDisplayIncomingCall carries them: a String from reportNewIncomingCall, or a Bundle.
    private static final Map<String, Object> incomingCallPayloads = Collections.synchronizedMap(new HashMap<>());

    public static RNCallKeepModule getInstance(ReactApplicationContext reactContext, boolean realContext) {
        if (instance == null) {
            Log.d(TAG, "[RNCallKeepModule] getInstance : " + (reactContext == null ? "null" : "ok"));
            instance = new RNCallKeepModule(reactContext);
            instance.registerReceiver();
            instance.fetchStoredSettings(reactContext);
        }
        if (realContext) {
            instance.setContext(reactContext);
        }
        return instance;
    }

    public static WritableMap getSettings(@Nullable Context context) {
        if (_settings == null) {
            fetchStoredSettings(context);
        }

        return _settings;
    }

    private RNCallKeepModule(ReactApplicationContext reactContext) {
        super(reactContext);
        // This line for listening to the Activity Lifecycle Events so we can end the calls onDestroy
        reactContext.addLifecycleEventListener(this);
        Log.d(TAG, "[RNCallKeepModule] constructor");

        this.reactContext = reactContext;
    }

    private static boolean isSelfManaged() {
        try {
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && _settings.hasKey("selfManaged") && _settings.getBoolean("selfManaged");
        } catch (Exception e) {
            return false;
        }
    }

    // Self-managed calls through Jetpack Core-Telecom, set up by the first registerPhoneAccount.
    private static CoreTelecomBridge coreTelecom;
    private static Boolean coreTelecomCompiled;

    private static boolean usesCoreTelecom() {
        boolean wanted;
        try {
            wanted = isSelfManaged() && _settings.hasKey("coreTelecom") && _settings.getBoolean("coreTelecom");
        } catch (Exception e) {
            wanted = false;
        }
        return wanted && isCoreTelecomCompiled();
    }

    // The option can come without the library, from a JavaScript update for instance: the calls then
    // go through VoiceConnectionService.
    private static synchronized boolean isCoreTelecomCompiled() {
        if (coreTelecomCompiled == null) {
            try {
                Class.forName(CoreTelecomBridge.IMPLEMENTATION);
                coreTelecomCompiled = true;
            } catch (ClassNotFoundException e) {
                coreTelecomCompiled = false;
                Log.e(TAG, "[RNCallKeepModule] coreTelecom is set, but CallKeep was built without Core-Telecom: add callkeepCoreTelecom=true to android/gradle.properties. Calls go through CallKeep's ConnectionService.");
            }
        }
        return coreTelecomCompiled;
    }

    private static boolean hasCalls() {
        CoreTelecomBridge backend = coreTelecom();
        return VoiceConnectionService.currentConnections.size() > 0 || (backend != null && backend.callCount() > 0);
    }

    /** The Core-Telecom backend when the settings ask for it and it is set up, otherwise null. */
    @Nullable
    private static CoreTelecomBridge coreTelecom() {
        return usesCoreTelecom() ? coreTelecom : null;
    }

    private static synchronized CoreTelecomBridge loadCoreTelecom(Context context) {
        if (coreTelecom == null) {
            try {
                coreTelecom = (CoreTelecomBridge) Class.forName(CoreTelecomBridge.IMPLEMENTATION)
                    .getConstructor(Context.class)
                    .newInstance(context.getApplicationContext());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Can't create CallKeep's Core-Telecom backend", e);
            }
        }
        return coreTelecom;
    }

    @Override
    public String getName() {
        return REACT_NATIVE_MODULE_NAME;
    }

    public void setContext(ReactApplicationContext reactContext) {
        Log.d(TAG, "[RNCallKeepModule] updating react context");
        this.reactContext = reactContext;
    }

    public ReactApplicationContext getContext() {
        return this.reactContext;
    }

    public void reportNewIncomingCall(String uuid, String number, String callerName, boolean hasVideo, String payload) {
        Log.d(TAG, "[RNCallKeepModule] reportNewIncomingCall, uuid: " + uuid + ", number: " + number + ", callerName: " + callerName);

        if (payload != null) {
            incomingCallPayloads.put(uuid, payload);
        }
        // didDisplayIncomingCall is sent once Telecom has created the call.
        this.displayIncomingCall(uuid, number, callerName, hasVideo);
    }

    public void startObserving() {
        // Native setup may run more than once while React is still starting.
        // Do not consume the pending actions until they can be delivered.
        if (this.reactContext == null || !this.reactContext.hasActiveCatalystInstance() || !hasListeners) {
            return;
        }
        WritableArray events;
        synchronized (delayedEvents) {
            if (delayedEvents.isEmpty()) {
                return;
            }
            events = Arguments.makeNativeArray(delayedEvents);
            delayedEvents.clear();
        }
        this.reactContext.getJSModule(RCTDeviceEventEmitter.class).emit("RNCallKeepDidLoadWithEvents", events);
    }

    public void initializeTelecomManager() {
        Context context = this.getAppContext();
        if (context == null) {
            Log.w(TAG, "[RNCallKeepModule][initializeTelecomManager] no react context found.");
            return;
        }
        initializeTelecomManager(context);
    }

    private static void initializeTelecomManager(Context context) {
        ComponentName cName = new ComponentName(context, VoiceConnectionService.class);
        String appName = getApplicationName(context);

        handle = new PhoneAccountHandle(cName, appName);
        telecomManager = (TelecomManager) context.getSystemService(Context.TELECOM_SERVICE);
    }



     /**
       * Monitors and logs phone call activities, and shows the phone state
       */
     private class LegacyCallStateListener extends PhoneStateListener {

         @Override
         public void onCallStateChanged(int state, String incomingNumber) {
             switch (state) {
                 case TelephonyManager.CALL_STATE_RINGING:
                     // Incoming call is ringing (not used for outgoing call).
                     break;
                 case TelephonyManager.CALL_STATE_OFFHOOK:
                     // Phone call is active -- off the hook.
                      // Check if there is active call in native
                      boolean isInManagedCall = RNCallKeepModule.this.checkIsInManagedCall();

                      // Only let the JS side know if there is active app call & active native call
                      if(RNCallKeepModule.this.hasActiveCall && isInManagedCall){
                         WritableMap args = Arguments.createMap();
                         RNCallKeepModule.this.sendEventToJS("RNCallKeepHasActiveCall",args);
                      }else if(hasCalls()){
                        // Will enter here for the first time to mark the app has active call
                         RNCallKeepModule.this.hasActiveCall = true;
                      }
                     break;
                 case TelephonyManager.CALL_STATE_IDLE:
                     // Phone is idle before and after phone call.
                     // If running on version older than 19 (KitKat),
                     // restart activity when phone call ends.
                     break;
                 default:
                     break;
             }
         }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private class CallStateListener extends TelephonyCallback implements TelephonyCallback.CallStateListener {

          @Override
          public void onCallStateChanged(int state) {
              switch (state) {
                  case TelephonyManager.CALL_STATE_RINGING:
                      // Incoming call is ringing (not used for outgoing call).
                      break;
                  case TelephonyManager.CALL_STATE_OFFHOOK:
                      // Phone call is active -- off the hook.

                      // Check if there is active call in native
                      boolean isInManagedCall = RNCallKeepModule.this.checkIsInManagedCall();

                      // Only let the JS side know if there is active app call & active native call
                      if(RNCallKeepModule.this.hasActiveCall && isInManagedCall){
                          WritableMap args = Arguments.createMap();
                          RNCallKeepModule.this.sendEventToJS("RNCallKeepHasActiveCall",args);
                      }else if(hasCalls()){
                        // Will enter here for the first time to mark the app has active call
                          RNCallKeepModule.this.hasActiveCall = true;
                      }
                      break;
                  case TelephonyManager.CALL_STATE_IDLE:
                      // Phone is idle before and after phone call.
                      // If running on version older than 19 (KitKat),
                      // restart activity when phone call ends.
                      break;
                  default:
                      break;
              }
          }
    }

    public void stopListenToNativeCallsState() {
        Log.d(TAG, "[RNCallKeepModule] stopListenToNativeCallsState");

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && callStateListener !=null){
            telephonyManager.unregisterTelephonyCallback(callStateListener);
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && handlerThread != null){
            // Unregister on the listener's thread, after any pending registration, then let the thread end.
            new Handler(handlerThread.getLooper()).post(new Runnable() {
                @Override
                public void run() {
                    if (legacyCallStateListener != null) {
                        telephonyManager.listen(legacyCallStateListener, PhoneStateListener.LISTEN_NONE);
                        legacyCallStateListener = null;
                    }
                }
            });
            handlerThread.quitSafely();
            handlerThread = null;
        }
    }

    public void listenToNativeCallsState() {
        Log.d(TAG, "[RNCallKeepModule] listenToNativeCallsState");
        Context context = this.getAppContext();
        int permissionCheck = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE);

        if (permissionCheck == PackageManager.PERMISSION_GRANTED) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                callStateListener = new CallStateListener();
                telephonyManager.registerTelephonyCallback(context.getMainExecutor(),callStateListener);
            } else {
                if (handlerThread == null) {
                    handlerThread = new HandlerThread("TelephonyManager");
                    handlerThread.start();
                }

                // PhoneStateListener runs its callbacks on the looper of the thread that creates it,
                // so create it on the handler thread instead of the caller's thread.
                new Handler(handlerThread.getLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        legacyCallStateListener = new LegacyCallStateListener();
                        telephonyManager.listen(legacyCallStateListener, PhoneStateListener.LISTEN_CALL_STATE);
                    }
                });
            }
        }
    }

    public boolean checkIsInManagedCall() {
        Context context = this.getAppContext();
        int permissionCheck = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE);

        if (permissionCheck == PackageManager.PERMISSION_GRANTED) {
            // Before Android 8 there are no self-managed calls: every call is a managed one.
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? telecomManager.isInManagedCall() : telecomManager.isInCall();
        }
        return false;
    }

    @ReactMethod
    public void checkIsInManagedCall(Promise promise) {
        boolean isInManagedCall = this.checkIsInManagedCall();
        promise.resolve(isInManagedCall);
    }

    @ReactMethod
    public void setSettings(ReadableMap options) {
        Log.d(TAG, "[RNCallKeepModule] setSettings : " + options);
        if (options == null) {
            return;
        }
        _settings = storeSettings(getAppContext(), options);
    }

    /**
     * Sets up self-managed calls from native code, before React Native runs or without it, so that
     * a service (an FCM service, for instance) can show an incoming call with the static
     * displayIncomingCall. It stores the settings and registers the phone account as setup() does,
     * but creates no module: the app shows its own incoming-call UI and listens to CallKeep's local
     * broadcasts. When React Native starts later, its module uses the same settings.
     * Self-managed mode only, Android 8 and later.
     */
    public static void setupNative(Context context, ReadableMap options) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                !options.hasKey("selfManaged") || !options.getBoolean("selfManaged")) {
            throw new IllegalArgumentException("Native setup requires self-managed calls on Android 8+");
        }
        _settings = storeSettings(context.getApplicationContext(), options);
        registerPhoneAccount(context.getApplicationContext());
        VoiceConnectionService.setPhoneAccountHandle(handle);
        // The state setup() ends in once the phone account is registered: available, so initialized.
        VoiceConnectionService.setAvailable(true);
    }

    @ReactMethod
    public void addListener(String eventName) {
      // Keep: Required for RN built in Event Emitter Calls.
    }

    @ReactMethod
    public void removeListeners(Integer count) {
      // Keep: Required for RN built in Event Emitter Calls.
    }

    @ReactMethod
    public void setup(ReadableMap options) {
        Log.d(TAG, "[RNCallKeepModule] setup : " + options);

        VoiceConnectionService.setAvailable(false);
        VoiceConnectionService.setInitialized(true);
        this.setSettings(options);

        if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (isSelfManaged()) {
                Log.d(TAG, "[RNCallKeepModule] API Version supports self managed, and is enabled in setup");
            }
            else {
                Log.d(TAG, "[RNCallKeepModule] API Version supports self managed, but it is not enabled in setup");
            }
        }

        // If we're running in self managed mode we need fewer permissions.
        if(isSelfManaged()) {
            Log.d(TAG, "[RNCallKeepModule] setup, adding RECORD_AUDIO in permissions in self managed");
            permissions = new String[]{ Manifest.permission.RECORD_AUDIO };
        }

        if (isConnectionServiceAvailable()) {
            this.registerPhoneAccount(options);
            this.registerEvents();
            this.startObserving();
            VoiceConnectionService.setAvailable(true);
        }
    }

    @ReactMethod
    public void registerPhoneAccount(ReadableMap options) {
        setSettings(options);

        if (!isConnectionServiceAvailable()) {
            Log.w(TAG, "[RNCallKeepModule] registerPhoneAccount ignored due to no ConnectionService");
            return;
        }

        Log.d(TAG, "[RNCallKeepModule] registerPhoneAccount");
        Context context = this.getAppContext();
        if (context == null) {
            Log.w(TAG, "[RNCallKeepModule][registerPhoneAccount] no react context found.");
            return;
        }

        registerPhoneAccount(context);
    }

    @ReactMethod
    public void registerEvents() {
        if (!isConnectionServiceAvailable()) {
            Log.w(TAG, "[RNCallKeepModule] registerEvents ignored due to no ConnectionService");
            return;
        }

        Log.d(TAG, "[RNCallKeepModule] registerEvents");

        this.hasListeners = true;
        this.startObserving();
        VoiceConnectionService.setPhoneAccountHandle(handle);
    }

    @ReactMethod
    public void unregisterEvents() {
        Log.d(TAG, "[RNCallKeepModule] unregisterEvents");

        this.hasListeners = false;
    }

    @ReactMethod
    public void displayIncomingCall(String uuid, String number, String callerName, boolean hasVideo) {
        this.displayIncomingCall(uuid, number, callerName, hasVideo, null);
    }

    public void displayIncomingCall(String uuid, String number, String callerName, boolean hasVideo, @Nullable Bundle payload) {
        if (!isConnectionServiceAvailable() || !hasPhoneAccount()) {
            Log.w(TAG, "[RNCallKeepModule] displayIncomingCall ignored due to no ConnectionService or no phone account");
            incomingCallPayloads.remove(uuid);
            return;
        }

        Log.d(TAG, "[RNCallKeepModule] displayIncomingCall, uuid: " + uuid + ", number: " + number + ", callerName: " + callerName + ", hasVideo: " + hasVideo + ", payload: " + payload);

        this.listenToNativeCallsState();
        addIncomingCall(this.getAppContext(), uuid, number, callerName, hasVideo, payload);
    }

    /**
     * Shows an incoming call from native code, with the phone account set up by setupNative (or
     * setup) in this process. Telecom then reports it through CallKeep's broadcasts, as for a call
     * shown from JavaScript.
     */
    public static void displayIncomingCall(Context context, String uuid, String number,
            String callerName, boolean hasVideo) {
        if (!isSelfManaged()) {
            throw new IllegalStateException("Call setup is required before native display");
        }
        initializeTelecomManager(context.getApplicationContext());
        addIncomingCall(context.getApplicationContext(), uuid, number, callerName, hasVideo, null);
    }

    private static void addIncomingCall(Context context, String uuid, String number, String callerName,
            boolean hasVideo, @Nullable Bundle payload) {
        if (usesCoreTelecom()) {
            if (payload != null) {
                incomingCallPayloads.put(uuid, payload);
            }
            loadCoreTelecom(context).displayIncomingCall(uuid, number, callerName, hasVideo);
            return;
        }

        Bundle extras = new Bundle();
        Uri uri = Uri.fromParts(PhoneAccount.SCHEME_TEL, number, null);

        extras.putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, uri);
        extras.putString(EXTRA_CALLER_NAME, callerName);
        extras.putString(EXTRA_CALL_UUID, uuid);
        extras.putString(EXTRA_HAS_VIDEO, String.valueOf(hasVideo));
        extras.putString(EXTRA_SELF_MANAGED, String.valueOf(isSelfManaged()));
        if (payload != null) {
            extras.putBundle(EXTRA_PAYLOAD, payload);
            incomingCallPayloads.put(uuid, payload);
        }
        telecomManager.addNewIncomingCall(handle, extras);
    }

    @ReactMethod
    public void answerIncomingCall(String uuid) {
        Log.d(TAG, "[RNCallKeepModule] answerIncomingCall, uuid: " + uuid);
        if (!isConnectionServiceAvailable() || !hasPhoneAccount()) {
            Log.w(TAG, "[RNCallKeepModule] answerIncomingCall ignored due to no ConnectionService or no phone account");
            return;
        }
        if (coreTelecom() != null) {
            coreTelecom().answerCall(uuid);
            return;
        }

        Connection conn = VoiceConnectionService.getConnection(uuid);
        if (conn == null) {
            Log.w(TAG, "[RNCallKeepModule] answerIncomingCall ignored because no connection found, uuid: " + uuid);
            return;
        }

        conn.onAnswer();
    }

    @ReactMethod
    public void startCall(String uuid, String number, String callerName, boolean hasVideo) {
        this.startCall(uuid, number, callerName, hasVideo, null);
    }

    public void startCall(String uuid, String number, String callerName, boolean hasVideo, @Nullable Bundle payload) {
        Log.d(TAG, "[RNCallKeepModule] startCall called, uuid: " + uuid + ", number: " + number + ", callerName: " + callerName + ", payload: " + payload);

        if (!isConnectionServiceAvailable() || !hasPhoneAccount() || !hasPermissions() || number == null) {
            Log.w(TAG, "[RNCallKeepModule] startCall ignored: " + isConnectionServiceAvailable() + ", " + hasPhoneAccount() + ", " + hasPermissions() + ", " + number);
            return;
        }

        if (coreTelecom() != null) {
            this.listenToNativeCallsState();
            coreTelecom().startCall(uuid, number, callerName, hasVideo);
            return;
        }

        Bundle extras = new Bundle();
        Uri uri = Uri.fromParts(PhoneAccount.SCHEME_TEL, number, null);

        Bundle callExtras = new Bundle();
        callExtras.putString(EXTRA_CALLER_NAME, callerName);
        callExtras.putString(EXTRA_CALL_UUID, uuid);
        callExtras.putString(EXTRA_CALL_NUMBER, number);
        callExtras.putString(EXTRA_HAS_VIDEO, String.valueOf(hasVideo));
        callExtras.putString(EXTRA_SELF_MANAGED, String.valueOf(isSelfManaged()));
        if (payload != null) {
            callExtras.putBundle(EXTRA_PAYLOAD, payload);
        }

        extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle);
        extras.putParcelable(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, callExtras);

        Log.d(TAG, "[RNCallKeepModule] startCall, uuid: " + uuid);
        this.listenToNativeCallsState();
        VoiceConnectionService.addPlacedCall(callExtras);
        try {
            telecomManager.placeCall(uri, extras);
        } catch (SecurityException e) {
            // hasPermissions() is checked above, but a permission can be revoked at any time.
            Log.w(TAG, "[RNCallKeepModule] startCall failed: " + e.getMessage());
            VoiceConnectionService.takePlacedCall(uuid, null);
        }
    }

    @ReactMethod
    public void endCall(String uuid) {
        Log.d(TAG, "[RNCallKeepModule] endCall called, uuid: " + uuid);
        if (!isConnectionServiceAvailable() || !hasPhoneAccount()) {
           Log.w(TAG, "[RNCallKeepModule] endCall ignored due to no ConnectionService or no phone account");
            return;
        }
        if (coreTelecom() != null) {
            coreTelecom().endCall(uuid);
            this.stopListenToNativeCallsState();
            this.hasActiveCall = false;
            return;
        }

        Connection conn = VoiceConnectionService.getConnection(uuid);
        if (conn == null) {
            Log.w(TAG, "[RNCallKeepModule] endCall ignored because no connection found, uuid: " + uuid);
            return;
        }
        Context context = this.getAppContext();
        AudioManager audioManager = (AudioManager) context.getSystemService(context.AUDIO_SERVICE);
        audioManager.setMode(AudioManager.MODE_NORMAL);
        conn.onDisconnect();
        this.stopListenToNativeCallsState();
        this.hasActiveCall = false;
        Log.d(TAG, "[RNCallKeepModule] endCall executed, uuid: " + uuid);
    }

    @ReactMethod
    public void endAllCalls() {
        Log.d(TAG, "[RNCallKeepModule] endAllCalls called");
        if (!isConnectionServiceAvailable() || !hasPhoneAccount()) {
            Log.w(TAG, "[RNCallKeepModule] endAllCalls ignored due to no ConnectionService or no phone account");
            return;
        }
        if (coreTelecom() != null) {
            coreTelecom().endAllCalls();
        }

        ArrayList<Map.Entry<String, VoiceConnection>> connections =
            new ArrayList<Map.Entry<String, VoiceConnection>>(VoiceConnectionService.currentConnections.entrySet());
        for (Map.Entry<String, VoiceConnection> connectionEntry : connections) {
            Connection connectionToEnd = connectionEntry.getValue();
            connectionToEnd.onDisconnect();
        }
        this.stopListenToNativeCallsState();
        this.hasActiveCall = false;
        Log.d(TAG, "[RNCallKeepModule] endAllCalls executed");
    }

    @ReactMethod
    public void checkPhoneAccountPermission(ReadableArray optionalPermissions, Promise promise) {
        Activity currentActivity = this.getCurrentReactActivity();

        if (!isConnectionServiceAvailable()) {
            String error = "ConnectionService not available for this version of Android.";
            Log.w(TAG, "[RNCallKeepModule] checkPhoneAccountPermission error " + error);
            promise.reject(E_ACTIVITY_DOES_NOT_EXIST, error);
            return;
        }
        if (currentActivity == null) {
            String error = "Activity doesn't exist";
            Log.w(TAG, "[RNCallKeepModule] checkPhoneAccountPermission error " + error);
            promise.reject(E_ACTIVITY_DOES_NOT_EXIST, error);
            return;
        }
        String[] optionalPermsArr = new String[optionalPermissions.size()];
        for (int i = 0; i < optionalPermissions.size(); i++) {
            optionalPermsArr[i] = optionalPermissions.getString(i);
        }

        final String[] allPermissions = Arrays.copyOf(permissions, permissions.length + optionalPermsArr.length);
        System.arraycopy(optionalPermsArr, 0, allPermissions, permissions.length, optionalPermsArr.length);

        hasPhoneAccountPromise = promise;

        if (!this.hasPermissions()) {
            WritableArray allPermissionaw = Arguments.createArray();
            for (String allPermission : allPermissions) {
               allPermissionaw.pushString(allPermission);
            }

            this.reactContext
                .getNativeModule(PermissionsModule.class)
                .requestMultiplePermissions(allPermissionaw, new Promise() {
                    @Override
                    public void resolve(@Nullable Object value) {
                        WritableMap grantedPermission = (WritableMap) value;
                        int[] grantedResult = new int[allPermissions.length];
                        for (int i=0; i<allPermissions.length; ++i) {
                            String perm = allPermissions[i];
                            grantedResult[i] = grantedPermission.getString(perm).equals("granted")
                                ? PackageManager.PERMISSION_GRANTED
                                : PackageManager.PERMISSION_DENIED;
                        }
                        RNCallKeepModule.onRequestPermissionsResult(REQUEST_READ_PHONE_STATE, allPermissions, grantedResult);
                    }

                    @Override
                    public void reject(String code, String message) {
                        hasPhoneAccountPromise.resolve(false);
                    }

                    @Override
                    public void reject(String code, Throwable throwable) {
                        hasPhoneAccountPromise.resolve(false);
                    }

                    @Override
                    public void reject(String code, String message, Throwable throwable) {
                        hasPhoneAccountPromise.resolve(false);
                    }

                    @Override
                    public void reject(Throwable throwable) {
                        hasPhoneAccountPromise.resolve(false);
                    }

                    @Override
                    public void reject(Throwable throwable, WritableMap userInfo) {
                        hasPhoneAccountPromise.resolve(false);
                    }

                    @Override
                    public void reject(String code, @NonNull WritableMap userInfo) {
                        hasPhoneAccountPromise.resolve(false);
                    }

                    @Override
                    public void reject(String code, Throwable throwable, WritableMap userInfo) {
                        hasPhoneAccountPromise.resolve(false);
                    }

                    @Override
                    public void reject(String code, String message, @NonNull WritableMap userInfo) {
                        hasPhoneAccountPromise.resolve(false);
                    }

                    @Override
                    public void reject(String code, String message, Throwable throwable, WritableMap userInfo) {
                        hasPhoneAccountPromise.resolve(false);
                    }

                    @Override
                    public void reject(String message) {
                        hasPhoneAccountPromise.resolve(false);
                    }
            });
            return;
        }

        promise.resolve(!hasPhoneAccount());
    }

    @ReactMethod
    public void checkDefaultPhoneAccount(Promise promise) {
        if (!isConnectionServiceAvailable() || !hasPhoneAccount()) {
            promise.resolve(true);
            return;
        }

        if (!Build.MANUFACTURER.equalsIgnoreCase("Samsung")) {
            promise.resolve(true);
            return;
        }

        boolean hasSim = telephonyManager.getSimState() != TelephonyManager.SIM_STATE_ABSENT;
        boolean hasDefaultAccount;
        try {
            hasDefaultAccount = telecomManager.getDefaultOutgoingPhoneAccount("tel") != null;
        } catch (SecurityException e) {
            // Without READ_PHONE_STATE there is no way to tell: don't ask the user to change it.
            Log.w(TAG, "[RNCallKeepModule] checkDefaultPhoneAccount: " + e.getMessage());
            hasDefaultAccount = true;
        }

        promise.resolve(!hasSim || hasDefaultAccount);
    }

    @ReactMethod
    public void getInitialEvents(Promise promise) {
        synchronized (delayedEvents) {
            promise.resolve(Arguments.makeNativeArray(delayedEvents));
        }
    }

    @ReactMethod
    public void clearInitialEvents() {
        synchronized (delayedEvents) {
            delayedEvents.clear();
        }
    }

    @ReactMethod
    public void setOnHold(String uuid, boolean shouldHold) {
        Log.d(TAG, "[RNCallKeepModule] setOnHold, uuid: " + uuid + ", shouldHold: " + (shouldHold ? "true" : "false"));
        if (coreTelecom() != null) {
            coreTelecom().setOnHold(uuid, shouldHold);
            return;
        }

        Connection conn = VoiceConnectionService.getConnection(uuid);
        if (conn == null) {
            Log.w(TAG, "[RNCallKeepModule] setOnHold ignored because no connection found, uuid: " + uuid);
            return;
        }

        if (shouldHold == true) {
            conn.onHold();
        } else {
            conn.onUnhold();
        }
    }

    @ReactMethod
    public void reportEndCallWithUUID(String uuid, int reason) {
        Log.d(TAG, "[RNCallKeepModule] reportEndCallWithUUID, uuid: " + uuid + ", reason: " + reason);
        if (!isConnectionServiceAvailable() || !hasPhoneAccount()) {
            return;
        }
        if (coreTelecom() != null) {
            coreTelecom().reportEndCall(uuid, reason);
            this.stopListenToNativeCallsState();
            return;
        }

        VoiceConnection conn = (VoiceConnection) VoiceConnectionService.getConnection(uuid);
        if (conn == null) {
            Log.w(TAG, "[RNCallKeepModule] reportEndCallWithUUID ignored because no connection found, uuid: " + uuid);
            return;
        }
        conn.reportDisconnect(reason);

        this.stopListenToNativeCallsState();
    }

   @Override
   public void onHostResume() {

   }

   @Override
   public void onHostPause() {

   }

   @Override
   public void onHostDestroy() {
       // The activity is gone, not the call: an unhandled configuration change (font size,
       // language), Back on Android 11 and earlier, or swiping the app away from Recents destroy it
       // while the app's JavaScript keeps running. Calls go on, as in other calling apps. They end
       // when the process dies (Telecom ends them) or when React Native stops (invalidate).
       Log.d(TAG, "[RNCallKeepModule] onHostDestroy: the activity is destroyed, calls go on");
   }

    @Override
    public void invalidate() {
        // React Native's instance is going away (a reload, an over-the-air update): the JavaScript
        // that handles the calls goes with it, so they end, unless native code owns them.
        WritableMap settings = getSettings(this.getAppContext());
        boolean endCalls = settings == null || !settings.hasKey("endCallsWhenReactNativeStops")
            || settings.getBoolean("endCallsWhenReactNativeStops");
        if (endCalls && coreTelecom() != null) {
            Log.d(TAG, "[RNCallKeepModule] invalidate: ending the Core-Telecom calls");
            coreTelecom().endAllCalls();
        } else if (endCalls) {
            // React Native may invalidate on a background thread; connections live on the main one.
            UiThreadUtil.runOnUiThread(() -> {
                ArrayList<VoiceConnection> connections = new ArrayList<>(VoiceConnectionService.currentConnections.values());
                Log.d(TAG, "[RNCallKeepModule] invalidate: ending " + connections.size() + " call(s)");
                for (Connection connection : connections) {
                    connection.onDisconnect();
                }
            });
        } else {
            Log.d(TAG, "[RNCallKeepModule] invalidate: calls kept, endCallsWhenReactNativeStops is false");
        }
        this.stopListenToNativeCallsState();
        super.invalidate();
    }

    @ReactMethod
    public void rejectCall(String uuid) {
        Log.d(TAG, "[RNCallKeepModule] rejectCall, uuid: " + uuid);
        if (!isConnectionServiceAvailable() || !hasPhoneAccount()) {
            Log.w(TAG, "[RNCallKeepModule] rejectCall ignored due to no ConnectionService or no phone account");
            return;
        }
        if (coreTelecom() != null) {
            this.stopListenToNativeCallsState();
            coreTelecom().rejectCall(uuid);
            return;
        }

        Connection conn = VoiceConnectionService.getConnection(uuid);
        if (conn == null) {
            Log.w(TAG, "[RNCallKeepModule] rejectCall ignored because no connection found, uuid: " + uuid);
            return;
        }
        this.stopListenToNativeCallsState();
        conn.onReject();
    }

    @ReactMethod
    public void setConnectionState(String uuid, int state) {
        Log.d(TAG, "[RNCallKeepModule] setConnectionState, uuid: " + uuid + ", state :" + state);
        if (!isConnectionServiceAvailable() || !hasPhoneAccount()) {
            Log.w(TAG, "[RNCallKeepModule] String ignored due to no ConnectionService or no phone account");
            return;
        }

        if (coreTelecom() != null) {
            // Core-Telecom has no ringing, dialing or initializing state to set.
            if (state == Connection.STATE_ACTIVE) {
                coreTelecom().setActive(uuid);
            } else if (state == Connection.STATE_HOLDING) {
                coreTelecom().setOnHold(uuid, true);
            } else {
                Log.w(TAG, "[RNCallKeepModule] setConnectionState(" + state + ") isn't supported with Core-Telecom");
            }
            return;
        }

        VoiceConnectionService.setState(uuid, state);
    }

    @ReactMethod
    public void setMutedCall(String uuid, boolean shouldMute) {
        Log.d(TAG, "[RNCallKeepModule] setMutedCall, uuid: " + uuid + ", shouldMute: " + (shouldMute ? "true" : "false"));
        if (coreTelecom() != null) {
            coreTelecom().setMuted(uuid, shouldMute);
            return;
        }
        Connection conn = VoiceConnectionService.getConnection(uuid);
        if (conn == null) {
            Log.w(TAG, "[RNCallKeepModule] setMutedCall ignored because no connection found, uuid: " + uuid);
            return;
        }

        CallAudioState newAudioState = null;
        //if the requester wants to mute, do that. otherwise unmute
        if (shouldMute) {
            newAudioState = new CallAudioState(true, conn.getCallAudioState().getRoute(),
                    conn.getCallAudioState().getSupportedRouteMask());
        } else {
            newAudioState = new CallAudioState(false, conn.getCallAudioState().getRoute(),
                    conn.getCallAudioState().getSupportedRouteMask());
        }
        conn.onCallAudioStateChanged(newAudioState);
    }
    /**
     * toggle audio route for speaker via connection service function
     * @param uuid
     * @param routeSpeaker
     */
    @ReactMethod
    public void toggleAudioRouteSpeaker(String uuid, boolean routeSpeaker) {
        Log.d(TAG, "[RNCallKeepModule] toggleAudioRouteSpeaker, uuid: " + uuid + ", routeSpeaker: " + (routeSpeaker ? "true" : "false"));
        if (coreTelecom() != null) {
            coreTelecom().setAudioRoute(uuid, routeSpeaker ? "Speaker" : "Phone", null);
            return;
        }
        VoiceConnection conn = (VoiceConnection) VoiceConnectionService.getConnection(uuid);
        if (conn == null) {
            Log.w(TAG, "[RNCallKeepModule] toggleAudioRouteSpeaker ignored because no connection found, uuid: " + uuid);
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Log.w(TAG, "[RNCallKeepModule] toggleAudioRouteSpeaker ignored: Connection.setAudioRoute needs Android 8");
            return;
        }
        if (routeSpeaker) {
            conn.setAudioRoute(CallAudioState.ROUTE_SPEAKER);
        } else {
            conn.setAudioRoute(CallAudioState.ROUTE_EARPIECE);
        }
    }

    @ReactMethod
    public void setAudioRoute(String uuid, String audioRoute, Promise promise){
        if (coreTelecom() != null) {
            coreTelecom().setAudioRoute(uuid, audioRoute, promise);
            return;
        }
        try {
            VoiceConnection conn = (VoiceConnection) VoiceConnectionService.getConnection(uuid);
            if (conn == null) {
                promise.reject("SetAudioRoute", "No call found with UUID " + uuid);
                return;
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                promise.reject("SetAudioRoute", "Setting the audio route needs Android 8 (API 26) or later");
                return;
            }
            if(audioRoute.equals("Bluetooth")) {
                Log.d(TAG,"[RNCallKeepModule] setting audio route: Bluetooth");
                conn.setAudioRoute(CallAudioState.ROUTE_BLUETOOTH);
                promise.resolve(true);
                return;
            }
            if(audioRoute.equals("Headset")) {
                Log.d(TAG,"[RNCallKeepModule] setting audio route: Headset");
                conn.setAudioRoute(CallAudioState.ROUTE_WIRED_HEADSET);
                promise.resolve(true);
                return;
            }
            if(audioRoute.equals("Speaker")) {
                Log.d(TAG,"[RNCallKeepModule] setting audio route: Speaker");
                conn.setAudioRoute(CallAudioState.ROUTE_SPEAKER);
                promise.resolve(true);
                return;
            }
            Log.d(TAG,"[RNCallKeepModule] setting audio route: Wired/Earpiece");
            conn.setAudioRoute(CallAudioState.ROUTE_WIRED_OR_EARPIECE);
            promise.resolve(true);
        } catch (Exception e) {
            promise.reject("SetAudioRoute", e.getMessage());
        }
    }

    @ReactMethod
    public void getAudioRoutes(Promise promise){
        WritableArray callRoutes = coreTelecom() != null ? coreTelecom().getAudioRoutes() : null;
        if (callRoutes != null) {
            promise.resolve(callRoutes);
            return;
        }
        try {
            Context context = this.getAppContext();
            if (context == null) {
                Log.w(TAG, "[RNCallKeepModule][getAudioRoutes] no react context found.");
                promise.reject("No react context found to list audio routes");
                return;
            }
            AudioManager audioManager = (AudioManager) context.getSystemService(context.AUDIO_SERVICE);
            WritableArray devices = Arguments.createArray();
            ArrayList<String> typeChecker = new ArrayList<>();
            AudioDeviceInfo[] audioDeviceInfo = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS + AudioManager.GET_DEVICES_OUTPUTS);
            String selectedAudioRoute = getSelectedAudioRoute(audioManager);
            for (AudioDeviceInfo device : audioDeviceInfo){
                String type = getAudioRouteType(device.getType());
                if(type != null && !typeChecker.contains(type)) {
                    WritableMap deviceInfo = Arguments.createMap();
                    deviceInfo.putString("name",  type);
                    deviceInfo.putString("type",  type);
                    if(type.equals(selectedAudioRoute)) {
                        deviceInfo.putBoolean("selected",  true);
                    }
                    typeChecker.add(type);
                    devices.pushMap(deviceInfo);
                }
            }
            promise.resolve(devices);
        } catch(Exception e) {
            promise.reject("GetAudioRoutes Error", e.getMessage());
        }
    }

    private String getAudioRouteType(int type){
        switch (type){
            case(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP):
            case(AudioDeviceInfo.TYPE_BLUETOOTH_SCO):
                return "Bluetooth";
            case(AudioDeviceInfo.TYPE_WIRED_HEADPHONES):
            case(AudioDeviceInfo.TYPE_WIRED_HEADSET):
                return "Headset";
            case(AudioDeviceInfo.TYPE_BUILTIN_MIC):
                return "Phone";
            case(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER):
                return "Speaker";
            default:
                return null;
        }
    }

    private String getSelectedAudioRoute(AudioManager audioManager){
        if(audioManager.isBluetoothScoOn()){
            return "Bluetooth";
        }
        if(audioManager.isSpeakerphoneOn()){
            return "Speaker";
        }
        if(audioManager.isWiredHeadsetOn()){
            return "Headset";
        }
        return "Phone";
    }

    @ReactMethod
    public void sendDTMF(String uuid, String key) {
        Log.d(TAG, "[RNCallKeepModule] sendDTMF, uuid: " + uuid + ", key: " + key);
        if (coreTelecom() != null) {
            Log.w(TAG, "[RNCallKeepModule] sendDTMF isn't supported with Core-Telecom");
            return;
        }
        Connection conn = VoiceConnectionService.getConnection(uuid);
        if (conn == null) {
            Log.w(TAG, "[RNCallKeepModule] sendDTMF ignored because no connection found, uuid: " + uuid);
            return;
        }
        char dtmf = key.charAt(0);
        conn.onPlayDtmfTone(dtmf);
    }

    @ReactMethod
    public void updateDisplay(String uuid, String displayName, String uri) {
        Log.d(TAG, "[RNCallKeepModule] updateDisplay, uuid: " + uuid + ", displayName: " + displayName+ ", uri: " + uri);
        if (coreTelecom() != null) {
            Log.w(TAG, "[RNCallKeepModule] updateDisplay isn't supported with Core-Telecom: a call keeps the name and number it was added with");
            return;
        }
        Connection conn = VoiceConnectionService.getConnection(uuid);
        if (conn == null) {
            Log.w(TAG, "[RNCallKeepModule] updateDisplay ignored because no connection found, uuid: " + uuid);
            return;
        }

        conn.setAddress(Uri.parse(uri), TelecomManager.PRESENTATION_ALLOWED);
        conn.setCallerDisplayName(displayName, TelecomManager.PRESENTATION_ALLOWED);
    }

    @ReactMethod
    public void hasPhoneAccount(Promise promise) {
        if (telecomManager == null) {
            this.initializeTelecomManager();
        }

        promise.resolve(hasPhoneAccount());
    }

    @ReactMethod
    public void hasOutgoingCall(Promise promise) {
        promise.resolve(VoiceConnectionService.hasOutgoingCall);
    }

    @ReactMethod
    public void hasPermissions(Promise promise) {
        promise.resolve(this.hasPermissions());
    }

    @ReactMethod
    public void setAvailable(Boolean active) {
        VoiceConnectionService.setAvailable(active);
    }

    @ReactMethod
    public void setForegroundServiceSettings(ReadableMap foregroundServerSettings) {
        if (foregroundServerSettings == null) {
            return;
        }

        // Retrieve settings and set the `foregroundService` value
        WritableMap settings = getSettings(null);
        if (settings != null) {
            settings.putMap("foregroundService", MapUtils.readableToWritableMap(foregroundServerSettings));
        }

        setSettings(settings);
    }

    @ReactMethod
    public void canMakeMultipleCalls(Boolean allow) {
        VoiceConnectionService.setCanMakeMultipleCalls(allow);
    }

    @ReactMethod
    public void setReachable() {
        VoiceConnectionService.setReachable();
    }

    @ReactMethod
    public void setCurrentCallActive(String uuid) {
        Log.d(TAG, "[RNCallKeepModule] setCurrentCallActive, uuid: " + uuid);
        if (coreTelecom() != null) {
            coreTelecom().setActive(uuid);
            return;
        }
        Connection conn = VoiceConnectionService.getConnection(uuid);
        if (conn == null) {
            Log.w(TAG, "[RNCallKeepModule] setCurrentCallActive ignored because no connection found, uuid: " + uuid);
            return;
        }

        conn.setConnectionCapabilities(conn.getConnectionCapabilities() | Connection.CAPABILITY_HOLD);
        conn.setActive();
    }

    @ReactMethod
    public void openPhoneAccounts() {
        Log.d(TAG, "[RNCallKeepModule] openPhoneAccounts");
        if (!isConnectionServiceAvailable()) {
            Log.w(TAG, "[RNCallKeepModule] openPhoneAccounts ignored due to no ConnectionService");
            return;
        }

        if (Build.MANUFACTURER.equalsIgnoreCase("Samsung") || Build.MANUFACTURER.equalsIgnoreCase("OnePlus") || Build.MANUFACTURER.equalsIgnoreCase("Oppo")) {
            Intent intent = new Intent();
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            intent.setComponent(new ComponentName("com.android.server.telecom",
                    "com.android.server.telecom.settings.EnableAccountPreferenceActivity"));

            Context context = this.getAppContext();
            if (context == null) {
                Log.w(TAG, "[RNCallKeepModule][openPhoneAccounts] no react context found.");
                return;
            }

            context.startActivity(intent);
            return;
        }

        openPhoneAccountSettings();
    }

    @ReactMethod
    public void openPhoneAccountSettings() {
        Log.d(TAG, "[RNCallKeepModule] openPhoneAccountSettings");
        if (!isConnectionServiceAvailable()) {
            Log.w(TAG, "[RNCallKeepModule] openPhoneAccountSettings ignored due to no ConnectionService");
            return;
        }

        Intent intent = new Intent(TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        Context context = this.getAppContext();
        if (context == null) {
            Log.w(TAG, "[RNCallKeepModule][openPhoneAccountSettings] no react context found.");
            return;
        }
        context.startActivity(intent);
    }

    public static Boolean isConnectionServiceAvailable() {
        // PhoneAccount is available since api level 23
        return Build.VERSION.SDK_INT >= 23;
    }

    @ReactMethod
    public void isConnectionServiceAvailable(Promise promise) {
        promise.resolve(isConnectionServiceAvailable());
    }

    @ReactMethod
    public void checkPhoneAccountEnabled(Promise promise) {
        promise.resolve(hasPhoneAccount());
    }

    @ReactMethod
    public void backToForeground() {
        Context context = getAppContext();
        if (context == null) {
            Log.w(TAG, "[RNCallKeepModule][backToForeground] no react context found.");
            return;
        }
        String packageName = context.getApplicationContext().getPackageName();
        Intent focusIntent = context.getPackageManager().getLaunchIntentForPackage(packageName).cloneFilter();
        Activity activity = getCurrentReactActivity();
        boolean isOpened = activity != null;
        Log.d(TAG, "[RNCallKeepModule] backToForeground, app isOpened ?" + (isOpened ? "true" : "false"));

        if (isOpened) {
            focusIntent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            activity.startActivity(focusIntent);
            if (isLocked(activity)) {
                requestUnlock(activity);
            }
        } else {
            focusIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (isLocked(context)) {
                // Ask for the unlock once the activity exists.
                final Application application = (Application) context.getApplicationContext();
                application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                    @Override public void onActivityCreated(Activity created, Bundle savedInstanceState) {
                        application.unregisterActivityLifecycleCallbacks(this);
                        requestUnlock(created);
                    }
                    @Override public void onActivityStarted(Activity a) {}
                    @Override public void onActivityResumed(Activity a) {}
                    @Override public void onActivityPaused(Activity a) {}
                    @Override public void onActivityStopped(Activity a) {}
                    @Override public void onActivitySaveInstanceState(Activity a, Bundle outState) {}
                    @Override public void onActivityDestroyed(Activity a) {}
                });
            }
            getReactApplicationContext().startActivity(focusIntent);
        }
    }

    // On a locked device the app comes to the front behind the lock screen: ask the user to unlock
    // (Android 8 and later), as iOS does when they open the app from the call screen.
    private boolean isLocked(Context context) {
        KeyguardManager keyguardManager = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && keyguardManager != null && keyguardManager.isKeyguardLocked();
    }

    @TargetApi(Build.VERSION_CODES.O)
    private void requestUnlock(Activity activity) {
        Log.d(TAG, "[RNCallKeepModule] backToForeground, asking to unlock the device");
        KeyguardManager keyguardManager = (KeyguardManager) activity.getSystemService(Context.KEYGUARD_SERVICE);
        keyguardManager.requestDismissKeyguard(activity, null);
    }

    public static void onRequestPermissionsResult(int requestCode, String[] grantedPermissions, int[] grantResults) {
        int permissionsIndex = 0;
        List<String> permsList = Arrays.asList(permissions);
        for (int result : grantResults) {
            if (permsList.contains(grantedPermissions[permissionsIndex]) && result != PackageManager.PERMISSION_GRANTED) {
                hasPhoneAccountPromise.resolve(false);
                return;
            }
            permissionsIndex++;
        }
        hasPhoneAccountPromise.resolve(true);
    }

    public Activity getCurrentReactActivity() {
        return this.reactContext.getCurrentActivity();
    }

    private static void registerPhoneAccount(Context context) {
        if (!isConnectionServiceAvailable()) {
            Log.w(TAG, "[RNCallKeepModule] registerPhoneAccount ignored due to no ConnectionService");
            return;
        }

        initializeTelecomManager(context);
        telephonyManager = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);

        if (usesCoreTelecom()) {
            // Core-Telecom registers its own phone account, for its own ConnectionService on
            // Android 13 and earlier, for the platform's call API (CallControl) on later versions.
            int backwardsCompatSdkLevel = _settings.hasKey("coreTelecomBackwardsCompatSdkLevel")
                ? (int) _settings.getDouble("coreTelecomBackwardsCompatSdkLevel") : 0;
            loadCoreTelecom(context).register(backwardsCompatSdkLevel);
            return;
        }

        String appName = getApplicationName(context);

        PhoneAccount.Builder builder = new PhoneAccount.Builder(handle, appName);
        if (isSelfManaged()) {
            builder.setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED);
        }
        else {
            builder.setCapabilities(PhoneAccount.CAPABILITY_CALL_PROVIDER);
        }

        if (_settings != null && _settings.hasKey("imageName")) {
            int identifier = context.getResources().getIdentifier(_settings.getString("imageName"), "drawable", context.getPackageName());
            Icon icon = Icon.createWithResource(context, identifier);
            builder.setIcon(icon);
        }

        PhoneAccount account = builder.build();

        telecomManager.registerPhoneAccount(account);
    }

    public void sendEventToJS(String eventName, @Nullable WritableMap params) {
        boolean isBoundToJS = this.reactContext.hasActiveCatalystInstance();
        Log.v(TAG, "[RNCallKeepModule] sendEventToJS, eventName: " + eventName + ", bound: " + isBoundToJS + ", hasListeners: " + hasListeners + " args : " + (params != null ? params.toString() : "null"));

        if (isBoundToJS && hasListeners) {
            this.reactContext.getJSModule(RCTDeviceEventEmitter.class).emit(eventName, params);
        } else {
            Map<String, Object> data = new HashMap<>();
            data.put("name", eventName);
            data.put("data", params == null ? new HashMap<String, Object>() : params.toHashMap());
            synchronized (delayedEvents) {
                delayedEvents.add(data);
            }
        }
    }

    private static String getApplicationName(Context appContext) {
        ApplicationInfo applicationInfo = appContext.getApplicationInfo();
        int stringId = applicationInfo.labelRes;

        return stringId == 0 ? applicationInfo.nonLocalizedLabel.toString() : appContext.getString(stringId);
    }

    private Boolean hasPermissions() {
        ReactApplicationContext context = getContext();

        boolean hasPermissions = true;
        for (String permission : permissions) {
            int permissionCheck = ContextCompat.checkSelfPermission(context, permission);
            if (permissionCheck != PackageManager.PERMISSION_GRANTED) {
                hasPermissions = false;
            }
        }

        return hasPermissions;
    }

    private boolean hasPhoneAccount() {
        if (telecomManager == null) {
            this.initializeTelecomManager();
        }

        if (isSelfManaged()) {
            return true;
        }

        return isConnectionServiceAvailable() && telecomManager != null &&
            hasPermissions() && telecomManager.getPhoneAccount(handle) != null &&
            telecomManager.getPhoneAccount(handle).isEnabled();
    }

    protected void registerReceiver() {
        if (!isReceiverRegistered) {
            isReceiverRegistered = true;
            voiceBroadcastReceiver = new VoiceBroadcastReceiver();
            IntentFilter intentFilter = new IntentFilter();
            intentFilter.addAction(ACTION_END_CALL);
            intentFilter.addAction(ACTION_ANSWER_CALL);
            intentFilter.addAction(ACTION_MUTE_CALL);
            intentFilter.addAction(ACTION_UNMUTE_CALL);
            intentFilter.addAction(ACTION_DTMF_TONE);
            intentFilter.addAction(ACTION_UNHOLD_CALL);
            intentFilter.addAction(ACTION_HOLD_CALL);
            intentFilter.addAction(ACTION_ONGOING_CALL);
            intentFilter.addAction(ACTION_AUDIO_SESSION);
            intentFilter.addAction(ACTION_CHECK_REACHABILITY);
            intentFilter.addAction(ACTION_SHOW_INCOMING_CALL_UI);
            intentFilter.addAction(ACTION_ON_SILENCE_INCOMING_CALL);
            intentFilter.addAction(ACTION_ON_CREATE_CONNECTION_FAILED);
            intentFilter.addAction(ACTION_ON_CREATE_OUTGOING_CONNECTION_FAILED);
            intentFilter.addAction(ACTION_DID_CHANGE_AUDIO_ROUTE);
            intentFilter.addAction(ACTION_DID_DISPLAY_INCOMING_CALL);

            if (this.reactContext != null) {
                LocalBroadcastManager.getInstance(this.reactContext).registerReceiver(voiceBroadcastReceiver, intentFilter);


                VoiceConnectionService.startObserving();
                if (coreTelecom() != null) {
                    coreTelecom().flushPendingEvents();
                }
            } else {
                isReceiverRegistered = false;
            }
        }
    }

    private Context getAppContext() {
        return this.reactContext != null ? this.reactContext.getApplicationContext() : null;
    }

    // Store all callkeep settings in JSON
    private static WritableMap storeSettings(@Nullable Context context, ReadableMap options) {
        if (context == null) {
            Log.w(TAG, "[RNCallKeepModule][storeSettings] no react context found.");
            return MapUtils.readableToWritableMap(options);
        }

        SharedPreferences sharedPref = context.getSharedPreferences("rn-callkeep", Context.MODE_PRIVATE);
        try {
            JSONObject jsonObject = MapUtils.convertMapToJson(options);
            String jsonString = jsonObject.toString();
            sharedPref.edit().putString("settings", jsonString).apply();
        } catch (JSONException e) {
            Log.w(TAG, "[RNCallKeepModule][storeSettings] exception: " + e);
        }
        return MapUtils.readableToWritableMap(options);
    }

    protected static void fetchStoredSettings(@Nullable Context fromContext) {
        if (instance == null && fromContext == null) {
            Log.w(TAG, "[RNCallKeepModule][fetchStoredSettings] no instance nor fromContext.");
            return;
        }
        Context context = fromContext != null ? fromContext : instance.getAppContext();
        _settings = new WritableNativeMap();
        if (context == null) {
            Log.w(TAG, "[RNCallKeepModule][fetchStoredSettings] no react context found.");
            return;
        }

        SharedPreferences sharedPref = context.getSharedPreferences("rn-callkeep", Context.MODE_PRIVATE);
        try {
            String jsonString = sharedPref.getString("settings", (new JSONObject()).toString());
            if (jsonString != null) {
                JSONObject jsonObject = new JSONObject(jsonString);

                _settings = MapUtils.convertJsonToMap(jsonObject);
            }
        } catch(JSONException e) {
        }
    }

    private class VoiceBroadcastReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            WritableMap args = Arguments.createMap();
            HashMap<String, String> attributeMap = (HashMap<String, String>)intent.getSerializableExtra("attributeMap");

            Log.d(TAG, "[RNCallKeepModule][onReceive] " + intent.getAction());

            switch (intent.getAction()) {
                case ACTION_END_CALL:
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    sendEventToJS("RNCallKeepPerformEndCallAction", args);
                    break;
                case ACTION_ANSWER_CALL:
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    args.putBoolean("withVideo", Boolean.valueOf(attributeMap.get(EXTRA_HAS_VIDEO)));
                    sendEventToJS("RNCallKeepPerformAnswerCallAction", args);
                    break;
                case ACTION_HOLD_CALL:
                    args.putBoolean("hold", true);
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    sendEventToJS("RNCallKeepDidToggleHoldAction", args);
                    break;
                case ACTION_UNHOLD_CALL:
                    args.putBoolean("hold", false);
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    sendEventToJS("RNCallKeepDidToggleHoldAction", args);
                    break;
                case ACTION_MUTE_CALL:
                    args.putBoolean("muted", true);
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    sendEventToJS("RNCallKeepDidPerformSetMutedCallAction", args);
                    break;
                case ACTION_UNMUTE_CALL:
                    args.putBoolean("muted", false);
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    sendEventToJS("RNCallKeepDidPerformSetMutedCallAction", args);
                    break;
                case ACTION_DTMF_TONE:
                    args.putString("digits", attributeMap.get("DTMF"));
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    sendEventToJS("RNCallKeepDidPerformDTMFAction", args);
                    break;
                case ACTION_ONGOING_CALL:
                    args.putString("handle", attributeMap.get(EXTRA_CALL_NUMBER));
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    args.putString("name", attributeMap.get(EXTRA_CALLER_NAME));
                    sendEventToJS("RNCallKeepDidReceiveStartCallAction", args);
                    break;
                case ACTION_AUDIO_SESSION:
                    sendEventToJS("RNCallKeepDidActivateAudioSession", null);
                    break;
                case ACTION_CHECK_REACHABILITY:
                    sendEventToJS("RNCallKeepCheckReachability", null);
                    break;
                case ACTION_SHOW_INCOMING_CALL_UI:
                    args.putString("handle", attributeMap.get(EXTRA_CALL_NUMBER));
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    args.putString("name", attributeMap.get(EXTRA_CALLER_NAME));
                    args.putString("hasVideo", attributeMap.get(EXTRA_HAS_VIDEO));
                    sendEventToJS("RNCallKeepShowIncomingCallUi", args);
                    break;
                case ACTION_WAKE_APP:
                    Intent headlessIntent = new Intent(reactContext, RNCallKeepBackgroundMessagingService.class);
                    headlessIntent.putExtra("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    headlessIntent.putExtra("name", attributeMap.get(EXTRA_CALLER_NAME));
                    headlessIntent.putExtra("handle", attributeMap.get(EXTRA_CALL_NUMBER));
                    Log.d(TAG, "[RNCallKeepModule] wakeUpApplication: " + attributeMap.get(EXTRA_CALL_UUID) + ", number : " + attributeMap.get(EXTRA_CALL_NUMBER) + ", displayName:" + attributeMap.get(EXTRA_CALLER_NAME));

                    ComponentName name = reactContext.startService(headlessIntent);
                    if (name != null) {
                        HeadlessJsTaskService.acquireWakeLockNow(reactContext);
                    }
                    break;
                case ACTION_ON_SILENCE_INCOMING_CALL:
                    args.putString("handle", attributeMap.get(EXTRA_CALL_NUMBER));
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    args.putString("name", attributeMap.get(EXTRA_CALLER_NAME));
                    sendEventToJS("RNCallKeepOnSilenceIncomingCall", args);
                    break;
                case ACTION_DID_DISPLAY_INCOMING_CALL:
                    String callUUID = attributeMap.get(EXTRA_CALL_UUID);
                    args.putString("callUUID", callUUID);
                    args.putString("handle", attributeMap.get(EXTRA_CALL_NUMBER));
                    args.putString("localizedCallerName", attributeMap.get(EXTRA_CALLER_NAME));
                    // reportNewIncomingCall used to send this event with the caller's name as `name`.
                    args.putString("name", attributeMap.get(EXTRA_CALLER_NAME));
                    args.putString("hasVideo", Boolean.parseBoolean(attributeMap.get(EXTRA_HAS_VIDEO)) ? "1" : "0");
                    args.putString("fromPushKit", "0");
                    Object payload = incomingCallPayloads.remove(callUUID);
                    if (payload instanceof Bundle) {
                        args.putMap("payload", Arguments.fromBundle((Bundle) payload));
                    } else if (payload != null) {
                        args.putString("payload", payload.toString());
                    }
                    sendEventToJS("RNCallKeepDidDisplayIncomingCall", args);
                    break;
                case ACTION_ON_CREATE_CONNECTION_FAILED:
                    incomingCallPayloads.remove(attributeMap.get(EXTRA_CALL_UUID));
                    args.putString("handle", attributeMap.get(EXTRA_CALL_NUMBER));
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    args.putString("name", attributeMap.get(EXTRA_CALLER_NAME));
                    sendEventToJS("RNCallKeepOnIncomingConnectionFailed", args);
                    break;
                case ACTION_ON_CREATE_OUTGOING_CONNECTION_FAILED:
                    args.putString("handle", attributeMap.get(EXTRA_CALL_NUMBER));
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    args.putString("name", attributeMap.get(EXTRA_CALLER_NAME));
                    sendEventToJS("RNCallKeepStartCallFailed", args);
                    break;
                case ACTION_DID_CHANGE_AUDIO_ROUTE:
                    args.putString("handle", attributeMap.get(EXTRA_CALL_NUMBER));
                    args.putString("callUUID", attributeMap.get(EXTRA_CALL_UUID));
                    args.putString("output", attributeMap.get("output"));
                    sendEventToJS("RNCallKeepDidChangeAudioRoute", args);
                    break;
            }
        }
    }
}
