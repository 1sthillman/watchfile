package app.asel.watchmic

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager

fun routeName(r: Int): String = when (r) {
    CallAudioState.ROUTE_BLUETOOTH -> "BLUETOOTH"
    CallAudioState.ROUTE_EARPIECE -> "AHİZE (telefon)"
    CallAudioState.ROUTE_SPEAKER -> "HOPARLÖR (telefon)"
    CallAudioState.ROUTE_WIRED_HEADSET -> "KABLOLU"
    else -> "bilinmiyor($r)"
}

fun modeName(m: Int): String = when (m) {
    AudioManager.MODE_NORMAL -> "NORMAL"
    AudioManager.MODE_RINGTONE -> "RINGTONE"
    AudioManager.MODE_IN_CALL -> "IN_CALL"
    AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
    else -> "$m"
}

/** Self-managed PhoneAccount: sistem bunu bir VoIP çağrısı gibi görür, saat çağrı moduna girer. */
object Phone {
    val address: Uri = Uri.fromParts(PhoneAccount.SCHEME_SIP, "asel@watchmic", null)

    fun handle(ctx: Context) =
        PhoneAccountHandle(ComponentName(ctx.applicationContext, TalkConnectionService::class.java), "watchmic")

    fun register(ctx: Context) {
        val tm = ctx.getSystemService(TelecomManager::class.java)
        val account = PhoneAccount.builder(handle(ctx), "Asel")
            .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
            .addSupportedUriScheme(PhoneAccount.SCHEME_SIP)
            .build()
        tm.registerPhoneAccount(account)
    }
}

class TalkConnection : Connection() {

    @Volatile
    var route: Int = -1

    // State'e dışarıdan erişim için
    val connectionState: Int
        get() = state

    init {
        setConnectionProperties(PROPERTY_SELF_MANAGED)
        setAudioModeIsVoip(true)
        setAddress(Phone.address, TelecomManager.PRESENTATION_ALLOWED)
        setCallerDisplayName("Asel", TelecomManager.PRESENTATION_ALLOWED)
    }

    fun answer() {
        if (state == STATE_ACTIVE || state == STATE_DISCONNECTED) return
        setActive()
        Bridge.log("Çağrı açıldı (aktif)")
        Talk.onActive(this)
    }

    fun finish(cause: Int) {
        if (state == STATE_DISCONNECTED) return
        setDisconnected(DisconnectCause(cause))
        destroy()
        Talk.onEnded(this)
    }

    override fun onShowIncomingCallUi() {
        Bridge.log("Telecom: gelen çağrı arayüzü istendi (otomatik açılacak)")
    }

    override fun onAnswer() = answer()

    override fun onAnswer(videoState: Int) = answer()

    override fun onReject() {
        Bridge.log("Çağrı reddedildi")
        finish(DisconnectCause.REJECTED)
    }

    override fun onDisconnect() {
        Bridge.log("Çağrı kapatıldı (saat veya sistem)")
        finish(DisconnectCause.LOCAL)
    }

    override fun onAbort() {
        finish(DisconnectCause.CANCELED)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onCallAudioStateChanged(state: CallAudioState?) {
        if (state == null) return
        route = state.route
        Bridge.log("Ses rotası: ${routeName(state.route)}")
    }
}

class TalkConnectionService : ConnectionService() {

    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ): Connection {
        Bridge.init(applicationContext)
        Bridge.log("Telecom: gelen bağlantı oluşturuluyor")
        val c = TalkConnection()
        c.setRinging()
        Talk.onConnection(c)
        
        // MANAV: Otomatik answer() KALDIRILDI!
        // Saat self-managed call'ı kendisi açacak (yeşil butona basınca)
        // Bu şekilde saat mikrofonu/hoparlörü düzgün aktive olacak
        
        Bridge.log("Çağrı zil çalıyor - SAATTE YEŞİL BUTONA BASIN!")
        
        return c
    }

    override fun onCreateIncomingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ) {
        Bridge.log("Telecom: gelen bağlantı reddedildi (iptal edilen çağrı henüz kapanmamış olabilir)")
        Talk.onRingFailed()
    }
}
