package app.asel.watchmic

import android.net.Uri
import android.telecom.CallRedirectionService
import android.telecom.PhoneAccountHandle

/**
 * Saat, favori kişiye dokunulunca telefona "ara" komutu gönderir (HFP).
 * Tetik numarası ise çağrıyı ağa gitmeden iptal ederiz; başka her çağrı aynen geçer.
 * Telecom 5 saniye içinde cevap bekler; her yol cancel / placeCallUnmodified ile bitmeli.
 */
class WatchRedirectService : CallRedirectionService() {

    override fun onPlaceCall(
        handle: Uri,
        initialPhoneAccount: PhoneAccountHandle,
        allowInteractiveResponse: Boolean
    ) {
        Bridge.init(applicationContext)
        val intercept = try {
            val dialed = (handle.schemeSpecificPart ?: "").filter { it.isDigit() }
            val trigger = Prefs.trigger(applicationContext).filter { it.isDigit() }
            trigger.isNotEmpty() && dialed == trigger
        } catch (t: Throwable) {
            Bridge.log("Yönlendirme kontrol hatası: ${t.message}")
            false
        }

        if (intercept) {
            Bridge.log("Saat araması yakalandı (${handle.schemeSpecificPart}); otomatik oturum başlatılıyor")
            // Çağrıyı iptal et
            cancelCall()
            // Hemen oturum başlat
            TalkService.start(applicationContext, fromWatch = true)
        } else {
            placeCallUnmodified()
        }
    }
}
