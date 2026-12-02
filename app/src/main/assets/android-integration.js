/**
 * Android Entegrasyon Köprüsü
 * 
 * Bu dosya Manav uygulamasının Android native özellikleri ile
 * iletişim kurmasını sağlar.
 */

// 1. PDF İndirme Örneği
function downloadPDF(fileName, pdfData) {
    if (!window.AndroidDownload) {
        console.error('Android köprüsü bulunamadı!');
        alert('PDF indirme sadece Android uygulamasında çalışır');
        return;
    }
    
    // PDF verisini base64'e çevir (eğer değilse)
    let base64Data;
    if (typeof pdfData === 'string' && pdfData.startsWith('data:application/pdf;base64,')) {
        base64Data = pdfData.split(',')[1];
    } else if (pdfData instanceof Blob) {
        // Blob'u base64'e çevir
        const reader = new FileReader();
        reader.onloadend = function() {
            const base64 = reader.result.split(',')[1];
            window.AndroidDownload.downloadFile(fileName, base64, 'application/pdf');
        };
        reader.readAsDataURL(pdfData);
        return;
    } else {
        base64Data = pdfData;
    }
    
    window.AndroidDownload.downloadFile(fileName, base64Data, 'application/pdf');
    console.log('PDF indiriliyor:', fileName);
}

// 2. Excel İndirme Örneği (XLSX)
function downloadExcel(fileName, excelData) {
    if (!window.AndroidDownload) {
        console.error('Android köprüsü bulunamadı!');
        alert('Excel indirme sadece Android uygulamasında çalışır');
        return;
    }
    
    // Excel verisini base64'e çevir
    let base64Data;
    if (typeof excelData === 'string' && excelData.startsWith('data:')) {
        base64Data = excelData.split(',')[1];
    } else if (excelData instanceof Blob) {
        const reader = new FileReader();
        reader.onloadend = function() {
            const base64 = reader.result.split(',')[1];
            window.AndroidDownload.downloadFile(
                fileName, 
                base64, 
                'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
            );
        };
        reader.readAsDataURL(excelData);
        return;
    } else {
        base64Data = excelData;
    }
    
    window.AndroidDownload.downloadFile(
        fileName, 
        base64Data, 
        'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
    );
    console.log('Excel indiriliyor:', fileName);
}

// 3. CSV İndirme Örneği
function downloadCSV(fileName, csvData) {
    if (!window.AndroidDownload) {
        console.error('Android köprüsü bulunamadı!');
        alert('CSV indirme sadece Android uygulamasında çalışır');
        return;
    }
    
    // CSV text'i base64'e çevir
    const base64Data = btoa(unescape(encodeURIComponent(csvData)));
    window.AndroidDownload.downloadFile(fileName, base64Data, 'text/csv');
    console.log('CSV indiriliyor:', fileName);
}

// 4. Sesli Tanıma Örneği
function startVoiceRecognition(callback) {
    if (!window.AndroidVoice) {
        console.error('Sesli tanıma köprüsü bulunamadı!');
        alert('Sesli tanıma sadece Android uygulamasında çalışır');
        return;
    }
    
    // Callback'i global yap
    window.onVoiceResult = function(text) {
        console.log('🎤 Tanınan metin:', text);
        if (callback) callback(text);
    };
    
    window.AndroidVoice.startListening('onVoiceResult');
    console.log('🎤 Sesli tanıma başlatıldı');
}

function stopVoiceRecognition() {
    if (window.AndroidVoice) {
        window.AndroidVoice.stopListening();
        console.log('🛑 Sesli tanıma durduruldu');
    }
}

function speak(text) {
    if (window.AndroidVoice) {
        window.AndroidVoice.speak(text);
    } else {
        console.warn('TTS sadece Android uygulamasında çalışır');
    }
}

// 5. Yardımcı Fonksiyonlar
function vibrate(duration = 50) {
    if (window.Android && window.Android.vibrate) {
        window.Android.vibrate(duration);
    }
}

function showToast(message) {
    if (window.Android && window.Android.toast) {
        window.Android.toast(message);
    } else {
        console.log('Toast:', message);
    }
}

// 6. jsPDF Desteği (eğer kullanılıyorsa)
function exportPDFWithJsPDF(doc, fileName) {
    // jsPDF doc objesinden PDF oluştur
    const pdfOutput = doc.output('blob');
    
    // Blob'u base64'e çevir ve indir
    const reader = new FileReader();
    reader.onloadend = function() {
        const base64 = reader.result.split(',')[1];
        if (window.AndroidDownload) {
            window.AndroidDownload.downloadFile(fileName, base64, 'application/pdf');
            showToast('PDF indiriliyor: ' + fileName);
        }
    };
    reader.readAsDataURL(pdfOutput);
}

// 7. XLSX Kütüphanesi Desteği (eğer kullanılıyorsa)
function exportExcelWithXLSX(workbook, fileName) {
    // XLSX.write ile binary oluştur
    const wbout = XLSX.write(workbook, { bookType: 'xlsx', type: 'array' });
    const blob = new Blob([wbout], { 
        type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' 
    });
    
    // Blob'u base64'e çevir ve indir
    const reader = new FileReader();
    reader.onloadend = function() {
        const base64 = reader.result.split(',')[1];
        if (window.AndroidDownload) {
            window.AndroidDownload.downloadFile(fileName, base64, 
                'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
            );
            showToast('Excel indiriliyor: ' + fileName);
        }
    };
    reader.readAsDataURL(blob);
}

// 8. Debug Fonksiyonu
function testAndroidBridge() {
    console.log('=== Android Köprü Testi ===');
    console.log('AndroidVoice:', window.AndroidVoice ? '✅ Hazır' : '❌ Yok');
    console.log('AndroidDownload:', window.AndroidDownload ? '✅ Hazır' : '❌ Yok');
    console.log('Android:', window.Android ? '✅ Hazır' : '❌ Yok');
    
    if (window.Android) {
        console.log('Cihaz Bilgisi:', window.Android.getDeviceInfo());
    }
    
    // Test PDF oluştur
    const testPDF = 'JVBERi0xLjMKJcTl8uXrp/Og0MTGCjQgMCBvYmoKPDwgL0xlbmd0aCA1IDAgUiAvRmlsdGVyIC9GbGF0ZURlY29kZSA+PgpzdHJlYW0KeAGdjr0OwjAMhHufwqMQKU6bpmWDBpYu7KhDH8ASLUKqFwTi7WlDN+jGSKd/f3cWYKxByj4g1FaY+RZSBGBtf/rZvBFAgOkq0p0M9tBuBqD0P5ORWgzxoN3SfHCZGnvRu/Y5ij4gKcE';
    console.log('Test PDF base64 (ilk 100 karakter):', testPDF);
}

// Global erişim için dışa aktar
window.AndroidIntegration = {
    downloadPDF,
    downloadExcel,
    downloadCSV,
    startVoiceRecognition,
    stopVoiceRecognition,
    speak,
    vibrate,
    showToast,
    exportPDFWithJsPDF,
    exportExcelWithXLSX,
    testAndroidBridge
};

console.log('✅ Android Integration loaded');
