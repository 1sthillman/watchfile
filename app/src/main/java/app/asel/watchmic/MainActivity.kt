package app.asel.watchmic

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.telecom.TelecomManager

/**
 * MainActivity - Sadece izin kontrolü ve Manav uygulamasına yönlendirme
 * 
 * Görevler:
 * 1. Gerekli izinleri kontrol et (ilk açılışta)
 * 2. Eksik izinler varsa iste
 * 3. Direkt ManavActivity'ye yönlendir
 */
class MainActivity : Activity() {

    companion object {
        private const val REQUEST_PERMISSIONS = 100
        private const val REQUEST_ROLE = 101
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Bridge ve Phone sistemini başlat
        Bridge.init(applicationContext)
        runCatching { Phone.register(applicationContext) }
        
        // Tetik numarasını ayarla (varsayılan)
        if (Prefs.trigger(applicationContext).isEmpty()) {
            Prefs.setTrigger(applicationContext, "5555555555")
        }
        
        // İzinleri kontrol et
        checkPermissionsAndLaunch()
    }

    private fun checkPermissionsAndLaunch() {
        val requiredPermissions = mutableListOf<String>().apply {
            // Temel izinler
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            
            // Bluetooth izinleri
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            }
            
            // Bildirim izni (Android 13+)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            
            // Depolama izinleri
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
                if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
                    add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }
        }
        
        // Eksik izinleri bul
        val notGranted = requiredPermissions.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        
        if (notGranted.isNotEmpty()) {
            Bridge.log("İzin isteniyor: ${notGranted.size} adet")
            requestPermissions(notGranted.toTypedArray(), REQUEST_PERMISSIONS)
        } else {
            // Tüm izinler var, özel izinleri kontrol et
            checkSpecialPermissions()
        }
    }

    private fun checkSpecialPermissions() {
        // Çağrı yönlendirme rolü kontrolü
        val roleManager = getSystemService(RoleManager::class.java)
        if (roleManager.isRoleAvailable(RoleManager.ROLE_CALL_REDIRECTION) && 
            !roleManager.isRoleHeld(RoleManager.ROLE_CALL_REDIRECTION)) {
            Bridge.log("Çağrı yönlendirme rolü isteniyor...")
            @Suppress("DEPRECATION")
            startActivityForResult(
                roleManager.createRequestRoleIntent(RoleManager.ROLE_CALL_REDIRECTION),
                REQUEST_ROLE
            )
            return
        }
        
        // Pil optimizasyonu kontrolü
        val powerManager = getSystemService(PowerManager::class.java)
        if (!powerManager.isIgnoringBatteryOptimizations(packageName)) {
            Bridge.log("Pil optimizasyonu kapatılıyor...")
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        }
        
        // Tüm hazırlıklar tamam, Manav'ı aç
        launchManav()
    }

    private fun launchManav() {
        Bridge.log("✅ Tüm izinler hazır, Manav açılıyor...")
        
        // Telecom hesabını kontrol et
        runCatching {
            val telecom = getSystemService(TelecomManager::class.java)
            if (telecom.getPhoneAccount(Phone.handle(this)) == null) {
                Phone.register(applicationContext)
            }
        }
        
        // Manav uygulamasını aç
        val intent = Intent(this, ManavActivity::class.java)
        startActivity(intent)
        finish() // MainActivity'yi kapat (geri tuşuyla dönmesin)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        
        if (requestCode == REQUEST_PERMISSIONS) {
            val allGranted = grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            if (allGranted) {
                Bridge.log("✅ İzinler verildi")
                checkSpecialPermissions()
            } else {
                Bridge.log("⚠️ Bazı izinler reddedildi, yine de devam ediliyor...")
                checkSpecialPermissions()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        
        if (requestCode == REQUEST_ROLE) {
            if (resultCode == RESULT_OK) {
                Bridge.log("✅ Çağrı yönlendirme rolü verildi")
            } else {
                Bridge.log("⚠️ Çağrı yönlendirme rolü reddedildi")
            }
            launchManav()
        }
    }
}
