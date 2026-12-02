(function() {
    if (window.__ttsShimActive) {
        return;
    }
    if (!window.Android || !window.Android.playAudio) {
        console.log('⚠️ TTS shim: Android bridge bulunamadı, native TTS yüklenmeyecek');
        return;
    }

    console.log('🔧 TTS shim başlatılıyor...');

    // Gerçek Android TTS seslerini al
    let androidVoices = [];
    let voicesLoaded = false;
    
    function loadVoices() {
        console.log('🔍 window.Android mevcut mu?', typeof window.Android);
        console.log('🔍 window.Android.getAvailableVoices mevcut mu?', typeof window.Android?.getAvailableVoices);
        
        try {
            if (window.Android && typeof window.Android.getAvailableVoices === 'function') {
                const voicesJson = window.Android.getAvailableVoices();
                console.log('📦 getAvailableVoices() döndü:', voicesJson);
                const newVoices = JSON.parse(voicesJson);
                
                if (newVoices.length > 0) {
                    androidVoices = newVoices;
                    voicesLoaded = true;
                    console.log('✅ Android TTS sesleri yüklendi:', androidVoices.length, 'ses bulundu');
                    console.log('🎤 İlk ses örneği:', JSON.stringify(androidVoices[0]));
                    
                    // voiceschanged event'ini tetikle (HTML sayfası bunu dinliyor olabilir)
                    if (typeof shimSynthesis !== 'undefined' && shimSynthesis) {
                        if (typeof shimSynthesis.onvoiceschanged === 'function') {
                            shimSynthesis.onvoiceschanged();
                        }
                        if (shimSynthesis.dispatchEvent) {
                            shimSynthesis.dispatchEvent(new Event('voiceschanged'));
                        }
                    }
                    
                    return true;
                } else {
                    console.warn('⚠️ getAvailableVoices() boş array döndü - TTS henüz hazır olmayabilir');
                    return false;
                }
            } else {
                console.error('❌ window.Android.getAvailableVoices fonksiyonu bulunamadı!');
                throw new Error('getAvailableVoices not found');
            }
        } catch (e) {
            console.error('❌ Android TTS sesleri alınamadı:', e.message || e);
            console.error('❌ Hata detayı:', e);
            return false;
        }
    }

    // Shim state
    const shimState = {
        queue: [],
        current: null,
        speaking: false
    };

    // SpeechSynthesisUtterance constructor
    function ShimUtterance(text) {
        this.text = text || '';
        this.lang = 'tr-TR';
        this.voice = null;
        this.volume = 1.0;
        this.rate = 1.0;
        this.pitch = 1.0;
        this.onstart = null;
        this.onend = null;
        this.onerror = null;
        this.onpause = null;
        this.onresume = null;
        this.onboundary = null;
    }

    // speechSynthesis API
    const shimSynthesis = {
        speaking: false,
        pending: false,
        paused: false,
        onvoiceschanged: null,

        speak: function(utterance) {
            console.log('🎯 speechSynthesis.speak() yakalandı:', utterance.text);
            
            if (!utterance || !utterance.text) {
                console.warn('⚠️ Boş utterance, atlanıyor');
                return;
            }

            shimState.queue.push(utterance);
            
            if (!shimState.speaking) {
                processQueue();
            }
        },

        cancel: function() {
            console.log('🛑 speechSynthesis.cancel() çağrıldı');
            shimState.queue = [];
            if (shimState.current) {
                window.Android.stopSpeaking();
                if (shimState.current.onerror) {
                    try {
                        shimState.current.onerror({ error: 'cancelled' });
                    } catch (e) {
                        console.error('onerror callback hatası:', e);
                    }
                }
                shimState.current = null;
            }
            shimState.speaking = false;
            this.speaking = false;
            this.pending = false;
        },

        pause: function() {
            console.log('⏸️ speechSynthesis.pause() - Android TTS pause desteklemiyor');
        },

        resume: function() {
            console.log('▶️ speechSynthesis.resume() - Android TTS resume desteklemiyor');
        },

        getVoices: function() {
            console.log('🔊 getVoices() çağrıldı, döndürülen:', androidVoices.length, 'ses');
            // Eğer sesler henüz yüklenmemişse, yeniden dene
            if (!voicesLoaded && androidVoices.length === 0) {
                console.log('⚠️ Sesler henüz yüklenmemiş, yeniden deneniyor...');
                loadVoices();
            }
            return androidVoices;
        },
        
        addEventListener: function(event, callback) {
            if (event === 'voiceschanged') {
                console.log('✅ voiceschanged event listener eklendi');
                this.onvoiceschanged = callback;
                // Sesler zaten yüklüyse hemen tetikle
                if (voicesLoaded && callback) {
                    setTimeout(callback, 0);
                }
            }
        },
        
        removeEventListener: function(event, callback) {
            if (event === 'voiceschanged' && this.onvoiceschanged === callback) {
                this.onvoiceschanged = null;
            }
        }
    };

    // İlk deneme (shimSynthesis tanımlandıktan sonra)
    if (!loadVoices()) {
        androidVoices = [{
            name: 'Android TTS (tr-TR) - Yükleniyor...',
            lang: 'tr-TR',
            localService: true,
            default: true
        }];
        console.log('⚠️ Fallback ses kullanılıyor');

        const retryDelays = [500, 1000, 2000, 5000];
        retryDelays.forEach(delay => {
            setTimeout(() => {
                if (!voicesLoaded) {
                    console.log(`🔄 TTS seslerini yeniden yükleme denemesi (${delay}ms sonra)...`);
                    if (loadVoices()) {
                        console.log('✅ Sesler başarıyla yeniden yüklendi!');
                    }
                }
            }, delay);
        });
    }

    function processQueue() {
        if (shimState.queue.length === 0) {
            shimState.speaking = false;
            shimSynthesis.speaking = false;
            shimSynthesis.pending = false;
            console.log('✅ Kuyruk boş, TTS durdu');
            return;
        }

        const utterance = shimState.queue.shift();
        shimState.current = utterance;
        shimState.speaking = true;
        shimSynthesis.speaking = true;
        shimSynthesis.pending = shimState.queue.length > 0;

        console.log('▶️ TTS başlatılıyor:', utterance.text);

        if (utterance.onstart) {
            try {
                utterance.onstart({ type: 'start' });
            } catch (e) {
                console.error('onstart callback hatası:', e);
            }
        }

        try {
            window.Android.playAudio(utterance.text);
        } catch (e) {
            console.error('❌ Android.playAudio hatası:', e);
            if (utterance.onerror) {
                try {
                    utterance.onerror({ error: 'synthesis-failed' });
                } catch (e2) {
                    console.error('onerror callback hatası:', e2);
                }
            }
            shimState.current = null;
            shimState.speaking = false;
            processQueue();
        }
    }

    // Android TTS bitişini dinle
    window.onTTSCompleted = function() {
        console.log('✅ Android TTS tamamlandı');
        
        const utterance = shimState.current;
        if (utterance && utterance.onend) {
            try {
                utterance.onend({ type: 'end' });
            } catch (e) {
                console.error('onend callback hatası:', e);
            }
        }

        shimState.current = null;
        shimState.speaking = false;
        
        // Kuyrukta başka utterance varsa devam et
        if (shimState.queue.length > 0) {
            processQueue();
        } else {
            shimSynthesis.speaking = false;
            shimSynthesis.pending = false;
        }
    };

    // Global scope'a yaz (writable: true - eğer başkası değiştirmek isterse)
    Object.defineProperty(window, 'speechSynthesis', {
        value: shimSynthesis,
        writable: true,
        configurable: true
    });

    Object.defineProperty(window, 'SpeechSynthesisUtterance', {
        value: ShimUtterance,
        writable: true,
        configurable: true
    });

    console.log('✅ TTS shim yuklendi, aktif mi:', !!window.speechSynthesis);
    window.__ttsShimActive = true;
    console.log('✅ Mevcut sesler:', window.speechSynthesis.getVoices().length);
})();
