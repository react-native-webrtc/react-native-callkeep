# Apps that shrink their code with R8 or ProGuard apply these rules to CallKeep.

# RNCallKeepModule creates the Core-Telecom backend by name: keep it and its constructor.
-keep class io.wazo.callkeep.coretelecom.CoreTelecomBackend {
    public <init>(android.content.Context);
}
