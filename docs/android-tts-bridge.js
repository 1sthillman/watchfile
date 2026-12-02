/**
 * Android TTS Bridge for WebView apps
 * 
 * Bu dosya Android WebView içinde çalışan web uygulamalarına
 * native Android TTS desteği ekler.
 * 
 * Kullanım:
 * 1. HTML'in <head> kısmında bu dosyayı yükleyin:
 *    <script src="tts_shim.js"></script>
 *    <script src="android-tts-bridge.js"></script>
 * 
 * 2. window.speechSynthesis otomatik olarak native Android TTS'e yönlendirilir
 * 
 * Not: Bu dosya browser'da çalışırsa sessiz kalır, zarar vermez.
 */

(function() {
    'use strict';
    
    // Browser'da (Android WebView dışında) çalışıyorsa, hiçbir şey yapma
    if (!window.Android || typeof window.Android.playAudio !== 'function') {
        console.log('[TTS Bridge] Android bridge bulunamadı - browser modunda çalışıyor');
        return;
    }
    
    console.log('[TTS Bridge] Android TTS bridge yükleniyor...');
    
    // window.Android mevcut ise ve tts_shim.js yüklüyse, zaten çalışıyor demektir
    // Bu dosya sadece bilgilendirme amaçlıdır
    
    // TTS durumunu log'la
    setTimeout(() => {
        const voices = window.speechSynthesis ? window.speechSynthesis.getVoices() : [];
        console.log('[TTS Bridge] Mevcut TTS sesleri:', voices.length);
        if (voices.length > 0) {
            console.log('[TTS Bridge] İlk ses:', voices[0].name, voices[0].lang);
        }
        
        // Test fonksiyonu
        window.testAndroidTTS = function(text) {
            if (!text) text = 'Android TTS testi başarılı';
            console.log('[TTS Bridge] Test konuşması:', text);
            const utterance = new SpeechSynthesisUtterance(text);
            utterance.lang = 'tr-TR';
            utterance.onstart = () => console.log('[TTS Bridge] Konuşma başladı');
            utterance.onend = () => console.log('[TTS Bridge] Konuşma bitti');
            utterance.onerror = (e) => console.error('[TTS Bridge] TTS hatası:', e);
            window.speechSynthesis.speak(utterance);
        };
        
        console.log('[TTS Bridge] Test fonksiyonu hazır: testAndroidTTS("merhaba")');
    }, 100);
})();
