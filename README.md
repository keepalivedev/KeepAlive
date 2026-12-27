## 🇹🇷 Türkçe Kullanım Kılavuzu ve Önerilen Ayarlar

Bu depo, yalnız yaşayan yaşlı bireyler ve acil durum takibi gereken kişiler için geliştirilen açık kaynaklı **KeepAlive** uygulamasının Türkçeleştirilmiş sürümünü ve doğrudan kurulabilir APK dosyasını içerir.

### 📥 İndirme ve Kurulum
1. Sağ taraftaki **Releases** bölümünden en güncel `.apk` dosyasını telefonunuza indirin.
2. Dosyaya tıklayarak kurulumu tamamlayın.
3. **Önemli (Android 13 / 14 / 15):** Kurulumdan sonra **Kullanım Erişimi** ve **SMS** izinlerini verebilmek için telefonun **Ayarlar > Uygulamalar > KeepAlive** sayfasına girin, sağ üst köşedeki **üç noktaya (⋮)** dokunun ve **"Kısıtlı ayarlara izin ver"** seçeneğini aktif edin.

---

### ⚙️ Önerilen Uygulama İçi Ayarlar (Yaşlı Takibi İçin)
* **Hareketsizlik Süresi (Inactivity Period):** Gün içinde kişinin telefonu kullanma sıklığına göre **4 ile 6 saat** arası önerilir.
* **Uyarı Süresi (Alert Grace Period):** Süre dolduğunda telefonun ekranında *"Orada mısınız?"* uyarısının ne kadar süre çalacağını belirler (**5 dakika** idealdir; bu sürede ekrana dokunulursa acil durum mesajı iptal edilir).
* **Dinlenme / Uyku Saatleri (Rest Period):** Gece uyku saatlerinde yanlış alarm gitmemesi için (örneğin **23:00 - 08:00** arası) mutlaka aktif edilmelidir.
* **Acil Durum İletişimi:** İnternet kesintilerine karşı en güvenilir yöntem olan **SMS Gönderimi**ni aktif edip yakınınızın telefon numarasını girin (isteğe bağlı olarak konum bilgisini de mesaja ekleyebilirsiniz).

---

### 🛡️ Arka Planda Kapanmayı ve Yanlışlıkla Silinmeyi Önleme
Telefonun (özellikle Xiaomi / Poco / Samsung cihazların) pil tasarrufu nedeniyle uygulamayı kapatmaması için:
1. **Otomatik Başlatma:** Uygulama Bilgisi menüsünden *Otomatik Başlatma (Autostart)* iznini açın.
2. **Pil Tasarrufu:** Pil ayarını *"Kısıtlama yok"* olarak işaretleyin.
3. **Son Uygulamalar Kilidi:** Son kullanılan uygulamalar ekranında KeepAlive penceresinin üzerine basılı tutup **Kilit** simgesini aktif edin.
4. **Yanlışlıkla Silmeyi Önleme:** Telefonun kendi *Uygulama Kilidi* özelliğiyle hem KeepAlive'ı hem de *Ayarlar* uygulamasını şifreleyin.

---

### ❓ Sıkça Sorulan Sorular (SSS)
* **Uygulama çok pil tüketir mi?** Hayır. Sürekli GPS açmak yerine sistemin ekran açılma ve uygulama kullanım istatistiklerini okuduğu için pil tüketimi %1'in altındadır.
* **İnternet kapalıyken çalışır mı?** Evet. Sistem tamamen cihaz içinde çalışır ve acil durumda hücresel şebeke üzerinden doğrudan **SMS** gönderir.
* **Gece uyurken yanlışlıkla alarm çalar mı?** Dinlenme saatleri (örneğin 23:00 - 08:00) ayarlandığında bu aralıkta hareketsizlik alarmı tetiklenmez.

# Keep Alive (Türkçe Kullanım Kılavuzu ve Dokümantasyon)

### Belirlenen süre boyunca cihazınızı kullanmadığınızda yakınlarınıza veya acil durum kişilerinize otomatik bildirim gönderen Android uygulaması

* **%100 Cihaz Tabanlı:** Bulut servisi veya hesap gerektirmez.
* **Tamamen Ücretsiz:** Reklam veya takipçi (tracker) içermez.
* **Minimum Pil Tüketimi:** Pil ömrüne en az etki edecek şekilde tasarlanmıştır.
* **Çoklu SMS Alıcısı:** Birden fazla kişiye aynı anda uyarı mesajı gönderebilir.
* **Özelleştirilebilir Uyarı Mesajı:** Gönderilecek acil durum mesajlarını dilediğiniz gibi düzenleyebilirsiniz.
* **Açık Kaynak:** Kaynak kodu GitHub üzerinde herkesin erişimine açıktır.
* **İsteğe Bağlı Konum Bilgisi:** Uyarı SMS'ine cihazın mevcut konumunu ekleyebilir.
* **İsteğe Bağlı Otomatik Arama:** Hoparlör açık şekilde belirlenen numarayı otomatik arayabilir.

---

## Nasıl Çalışır?
Keep Alive, cihaz kullanımını tespit etmek için telefonun kilit ekranını veya seçtiğiniz belirli uygulamaların kullanımını izler. Belirlenen süre boyunca cihazınız kilitlenmez veya kilidi açılmazsa ekranda **"Orada mısınız?"** uyarısı görüntülenir. Bu uyarı onaylanmazsa **Acil Durum Uyarısı** tetiklenir. Yapılandırdığınız Acil Durum Kişisi Ayarlarına göre, yardıma ihtiyacınız olabileceğini bildirmek için bir veya daha fazla SMS gönderilir ve/veya telefon araması başlatılır. Konum özelliği etkinleştirilmişse, yerinizin kolayca bulunması için konum bilginizi içeren ikinci bir SMS daha gönderilir.

## Özellikler
* %100 cihaz üzerinde çalışır, bulut servisi veya üyelik gerektirmez.
* Reklamsız ve takipçisiz ücretsiz kullanım.
* Minimum pil tüketimi.
* Birden fazla kişiye SMS gönderimi.
* Özelleştirilebilir uyarı mesajları.
* **İsteğe Bağlı:** SMS içeriğine konum bilgisi ekleme.
* **İsteğe Bağlı:** Hoparlör açık şekilde otomatik telefon araması yapma.
* **İsteğe Bağlı:** Özel bir URL adresine HTTP isteği (Webhook) gönderme.

---

## Cihaz Yeniden Başlatma Davranışı
Telefonunuz yeniden başlatılırsa (kapanıp açılırsa), ekran kilidi açılana kadar Keep Alive son etkinlikleri kontrol edemez. Bu, tüm uygulamaları etkileyen bir Android güvenlik kısıtlamasıdır.

* **Android 7.0 ve üzeri:** Ekran kilidi açılmadan önce bile uyarı gönderebilir ancak bunun için son kaydedilen alarm durumunu baz alır. Cihaz kilitliyken alarm süresi zaten dolmuşsa veya dolarsa, Keep Alive hareketsiz kaldığınızı varsayar ve *"Orada mısınız?"* bildirimini gönderir. Bu bildirim onaylanmazsa (yeniden başlatmadan hemen önce telefonu kullanmış olsanız bile) acil durum uyarısı gönderilir. Bildirimden sonra ekran kilidini açmanız etkinlik kanıtı sayılır ve uyarı iptal edilir.
* **Android 7.0 altı:** Ekran kilidi açılana kadar uygulama hiç çalışamaz ve uyarı gönderilemez.

---

## Çoklu Kullanıcı ve Profiller
Keep Alive yalnızca yüklü olduğu kullanıcı profilindeki etkinlikleri görebilir:
* **Ana profilde yüklüyse (başka bir profilde çalışıyorsanız):** Diğer profildeki etkinliklerinizi doğrudan göremez. Android 12 ve sonrasında kontrol anında diğer profil ön planda, kilidi açık ve ekranı açıksa cihazı kullanımda kabul eder.
* **İkincil profilde yüklüyse:** Android cihaz açıldığında yalnızca ana profili başlatır. Yeniden başlatma sonrası o profile geçiş yapılana kadar Keep Alive çalışamaz ve uyarı gönderemez.

---

## Gereksinimler
* **Aktif SIM Kart:** SMS göndermek ve telefon araması yapmak için gereklidir (Cihaz destekliyorsa Wi-Fi üzerinden arama ve mesajlaşma da kullanılabilir).

---

## Ana Ayarlar

* **İzleme Yöntemi (Monitoring Method):**
  * *Cihaz Kilitleme/Kilit Açma:* Cihaz kullanımını tespit etmek için kilit ekranını kullanır (**Önerilen**).
  * *Uygulama İzleme:* Cihaz kullanımını tespit etmek için yalnızca seçtiğiniz bir veya daha fazla uygulamanın açılmasını baz alır.
* **Uyarı Öncesi Hareketsizlik Süresi (Hours of Inactivity Before Prompt):**
  * *"Orada mısınız?"* bildirimi gönderilmeden önce telefonun en son kilitlenmesinden/açılmasından itibaren geçmesi gereken saat süresidir (Varsayılan: **12 saat**). Cihaz düşük güç modundaysa veya Rahatsız Etmeyin (DnD) modundaysa işletim sistemi tarafından 1 saate kadar geciktirilebilir.
* **Bekleme Süresi (Minutes to Wait):**
  * *"Orada mısınız?"* uyarısı bu süre içinde onaylanmazsa Acil Durum Uyarısı gönderilir (Varsayılan: **60 dakika**). Gecikme olmadan tam zamanında çalışır.
* **Tam Ekran 'Orada mısınız?' Uyarısı Göster:**
  * Etkinleştirilirse, kontrol tetiklendiğinde diğer uygulamaların üzerinde tam ekran bir uyarı penceresi açılır; gözden kaçmayı önler ve yanlış alarmları engeller (*Üstte Gösterme / Manage Overlay* izni gerektirir).
* **Hata Ayıklama Günlüğü (Debug Logging):**
  * Keep Alive'ın yaptığı işlemlerin kaydını tutar (Menüdeki *Debug Logs* altından görüntülenebilir).
* **Dinlenme / Uyku Saatleri Aralığı (Rest Period Time Range):**
  * Hareketsizliğin sayılmayacağı saat aralığıdır. Örneğin; *Hareketsizlik Süresi* 6 saat ve *Dinlenme Süresi* `22:00 – 06:00` olarak ayarlandıysa ve cihaz en son `18:00`'de kullanıldıysa, *"Orada mısınız?"* kontrolü saat `08:00`'e kadar gönderilmez. *(Not: Kontrol uyku saatinden **önce** başlatılmışsa, uyarı mesajı uyku saati içinde de gönderilebilir).*
* **Uyarı Sonrası İzlemeyi Otomatik Yeniden Başlat:**
  * Etkinleştirilirse, bir Acil Durum Uyarısı gönderildikten sonra izleme döngüsü otomatik olarak yeniden başlatılır.
* **Uyarı Webhook'u (Alert Webhook):**
  * Uyarı tetiklendiğinde belirlenen adrese HTTP isteği gönderilmesini sağlar.

---

## Acil Durum Kişisi Ayarları

* **SMS Kişileri:**
  * *Telefon Numarası:* Uyarı SMS'inin gönderileceği numara.
  * *İsim veya Yakınlık Derecesi (İsteğe Bağlı):* Uygulama içinde numarayı kolay tanımanız için "Kızım", "Oğlum" gibi etiketler ekleyebilirsiniz (Gönderilen SMS metninde görünmez).
  * *Uyarı Mesajı:* Uyarı tetiklendiğinde gönderilecek özel mesaj metni.
  * *Konumu Dahil Et:* Etkinleştirilirse konum bilginiz ikinci bir SMS ile gönderilir (Cihazın Konum servisleri açık olmalıdır).
* **Telefon Araması (İsteğe Bağlı):**
  * *Telefon Numarası:* Uyarı tetiklendiğinde bu numara **hoparlör açık** şekilde otomatik olarak aranır.

---

## Gerekli İzinler

* **Kullanım Erişimi (Usage Stats):** Kilit ve kilit açma olaylarını kontrol ederek telefonun en son ne zaman kullanıldığını belirlemek için gereklidir.
* **Tam Zamanlı Alarmlar (Schedule Exact Alarms):** Cihaz boştayken veya Rahatsız Etmeyin modundayken bile alarmların zamanında çalmasını sağlar.
* **SMS Gönderme (Send SMS):** Acil durum kişilerinize SMS göndermek için kullanılır.
* **Bildirim Gönderme:** *"Orada mısınız?"* ve *"Uyarı tetiklendi"* bildirimlerini göstermek için gereklidir.

### İsteğe Bağlı İzinler
* **Tam Konum ve Arka Plan Konumu:** *Konumu Dahil Et* seçeneği açıksa, cihaz boştayken doğru konum bilgisini paylaşmak için gereklidir.
* **Arama Yapma ve Yönetme:** Otomatik telefon araması yapılandırılmışsa gereklidir.
* **Diğer Uygulamaların Üzerinde Gösterme (Manage Overlays):** Tam ekran *"Orada mısınız?"* uyarısı veya cihaz boştayken otomatik arama başlatmak için gereklidir.

---

## Uygulama Kısıtlamaları ve Pil Ayarları (Çok Önemli)
Modern Android sürümleri, uzun süre arayüzü açılmayan uygulamaların izinlerini otomatik olarak kaldırır. Keep Alive ayarlandıktan sonra kullanıcı müdahalesi gerektirmediği için sistem tarafından kısıtlanabilir:
1. **Kullanılmayan Uygulamayı Duraklatmayı Kapatın:** Telefonun *Ayarlar > Uygulamalar > Keep Alive* ekranına gidin ve **"Kullanılmıyorsa uygulama etkinliğini duraklat"** seçeneğini **Kapalı** yapın.
2. **Pil Kullanımını Sınırsız Yapın:** Android 9 ve üzeri cihazlarda pil tasarrufu arka plan kontrollerini engelleyebilir. Uygulama Bilgisi ekranından **Pil** bölümüne girin ve **"Kısıtlama yok" (Unrestricted)** seçeneğini işaretleyin.
3. **APK Kurulumunda Kısıtlı Ayarlar (Android 13/14/15):** GitHub'dan indirilen APK kurulumlarında *Kullanım Erişimi* ve *SMS* izinlerini açabilmek için *Uygulama Bilgisi* ekranında sağ üstteki **üç noktaya (⋮)** dokunup **"Kısıtlı ayarlara izin ver"** seçeneğini onaylayın.


# Keep Alive
Keep Alive will send a custom message via SMS to one or more people if you haven't used your device in a given period of time. 
Intended to be used as a failsafe for those living alone in case of an accident or other emergency.
Once the settings are configured, no further interaction is required.

[<img src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png"
alt="Get it on Google Play"
height="80">](https://play.google.com/store/apps/details?id=io.keepalive.android)
[<img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png"
     alt="Get it on F-Droid"
     height="80">](https://f-droid.org/packages/io.keepalive.android/)
[<img src="assets/get-it-on-github.svg"
     alt="Get it on GitHub"
     height="80">](https://github.com/keepalivedev/KeepAlive/releases)

There is also a 'Lite' version available for F-Droid that removes the Internet permission and Webhook functionality. 
[<img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png"
alt="Get it on F-Droid (Lite)"
height="80">](https://f-droid.org/packages/io.keepalive.lite.android/)

### Verifying GitHub releases

All APKs published on the [Releases](https://github.com/keepalivedev/KeepAlive/releases) page (including the Lite variant) are signed with the same certificate. To verify a downloaded APK before installing it:

```
apksigner verify --print-certs KeepAlive.apk
```

The certificate SHA-256 digest should be:

```
c45567b712d6fd7979df14f66f8a5c25859ee223e1f07e915a7eee201c14baef
```

Note that builds installed from an app store may be signed differently (for example by Google's Play App Signing); the digest above applies to the APKs from the GitHub Releases page.

The same fingerprint is also published at [keep-alive.io](https://keep-alive.io/#verify).

Available Translations: Chinese (CN), French (CA), German (DE), Italian (IT), Polish (PL), Russian (RU), Spanish (ES) <br/>
Supports Android 5.1 (API 22) and up

## How it Works
  Keep Alive uses your device's lock screen, or the usage of specific app(s), to detect activity.
  If your device hasn't been locked or unlocked within a set period of time, you will be prompted with an 'Are you there?' notification.
  If this notification is not acknowledged an Alert will be triggered. Based on the configured Emergency Contact Settings, 
  one or more SMS messages and/or a phone call will be placed to notify others that you may be in need of assistance.
  If enabled, a second SMS will be sent with location information to aid others in locating you.

## Features
- 100% Device-based, no cloud services or accounts required
- Free with no ads or trackers
- Minimal Battery Usage
- Multiple SMS Recipients
- Custom Alert Messages
- Optional: Include Location Information in SMS
- Optional: Place a phone call with speakerphone enabled
- Optional: Send an HTTP request to a custom URL

## Device Reboot Behavior
  If your device restarts, Keep Alive will not be able to check for recent activity until the screen is unlocked. 
  This is an Android limitation that affects all apps.

  **On Android 7.0+**, Keep Alive can still send an alert before the screen is unlocked but must rely on its last saved alarm 
  state to decide what to do. If an alarm was already due or comes due while the device is still locked, Keep Alive 
  will assume you have been inactive and send the 'Are you there?' notification. If that notification is not 
  acknowledged, the alert will be sent — even if you were using the device right before the reboot. Unlocking the 
  device after an 'Are you there?' notification is treated as proof of activity and the notification will be canceled.

  **On Android versions below 7.0**, Keep Alive **cannot run at all** until the screen is unlocked. If you are unable 
  to unlock your device after a reboot, the alert will **not** be sent.


## Multiple Users and Profiles
  Keep Alive only sees activity in the user profile it is installed in. On a device with more than one user profile 
  this limits where it can be used:

  - **Installed in the owner profile while you work in another profile:** Keep Alive cannot see your activity in the
    other profile. On Android 12 and later it treats the device as in use when, at the time of a check, another
    profile is in the foreground, unlocked and has its screen on, which avoids most false alerts. It cannot see activity that happened
    between checks, so a check that finds the device locked or the screen off can still lead to an alert, and the 'Are you there?'
    prompt is not shown while another profile is in the foreground. On older Android versions it cannot see the
    other profile at all and may send a false alert.
  - **Installed in a secondary profile:** Android only starts the owner profile when the device boots. After a reboot, 
    Keep Alive cannot run at all until you switch to that profile again, and no alert can be sent until then. The 
    main screen shows a warning when Keep Alive is running in a secondary profile.

## Requirements
  - **Active SIM** - used to send SMS and place phone calls
    - WiFi calling and messaging will be used if the device supports it

## Main Settings
- **Monitoring Method**
  - **Device Lock/Unlock**: Use the lock screen to detect device usage (recommended)
  - **App Monitoring**: Select one or more apps that will be used to detect device usage
- **Hours of Inactivity Before Prompt** 
  - How many hours since your phone was last locked or unlocked before you are prompted with an 'Are you there?' notification
  - May be delayed up to an hour by the OS if the device has low power or is in DnD mode
  - Default is 12 hours
- **Minutes to Wait**
  - If the 'Are you there?' prompt is not acknowledged within this time, an Alert will be sent
  - Will not be delayed
  - Default is 60 minutes
- **Show Full-Screen 'Are you there?' Prompt**
  - If enabled, a full-screen prompt is displayed over other apps when the 'Are you there?' check is triggered, making it harder to miss and helping to prevent a false alert
  - Requires the Manage Overlay permission
- **Debug Logging**
  - Keeps a log of what Keep Alive does, viewable from the menu under Debug Logs. It is the first thing to 
    include when reporting a problem
  - Enabled by default and limited to the most recent entries; when disabled nothing new is written to the log
- **Rest Period Time Range**
  - A range of time during which inactivity will not be counted
  - For example, with 'Hours of Inactivity' set at 6 hours and a Rest Period of 22:00 – 6:00, if the device is last used at 18:00, the 'Are you there?' check would not be sent until 8:00  
  - Note that an alert can still be sent during a rest period if the 'Are you there?' check was sent BEFORE the start of a rest period
- **Auto-Restart Monitoring After Alert**
  - If enabled, monitoring will be automatically restarted after an Alert is sent
- **Alert Webhook**
  - Configure an HTTP request to be sent when an alert is triggered

## Emergency Contact Settings
- **SMS Contact(s)**:
  - **Phone Number**: the phone number to send the Alert SMS to
  - **Name or Relationship (Optional)**: a label such as "Daughter" that is shown with the number inside the 
    app so the right person is easy to recognise. It is not part of any message that is sent
  - **Alert Message**: the message that will be sent when an Alert is triggered
  - **Include Location**: if enabled, your location will be included in a second SMS. The device's location 
    services must be turned on; the main screen shows a 'Location Services Off' warning if they are not
- **Phone Call (Optional)**: 
  - **Phone Number**: when an Alert is triggered a phone call will be placed to this number with speakerphone enabled

## Permissions

Keep Alive requires the following permissions to operate properly:

* **Usage Stats**: Used to determine when your phone was last used by checking for lock and unlock events
* **Schedule Exact Alarms**: Needed to ensure that we can set alarms that go off even when the device is idle or in Do-Not-Disturb mode
* **Send SMS**: Used to send SMS messages to your emergency contact(s)
* **Send Notifications**: Used to display the 'Are you there?' and 'Alert triggered' notifications

### Optional Permissions
If Include Location is enabled:
* **Precise Location**: Necessary so that we have the most accurate location information to share with your emergency contacts
* **Background Location**: Necessary to be able to get location information when the device is idle

If a Phone Call number is configured:
* **Make and Manage Calls**: Basic permission to make phone calls

If the full-screen 'Are you there?' prompt is enabled or a Phone Call number is configured:
* **Manage Overlays**: Necessary to show the full-screen prompt over other apps and to place phone calls when the device is idle


## App Restrictions / App Hibernation 
Android now automatically removes permissions for apps that have not been used recently. 
Keep Alive, once the settings are configured, does not need any further interaction and may have its 
permissions revoked, possibly preventing it from sending an Alert. 
Keep Alive was designed to operate as unobtrusively as possible and, as an alternative to bugging the user to
open the app periodically, expects this behavior to be disabled. On the most recent version of Android this is called 
'Pause app activity if unused' and can be found on the App Info screen for Keep Alive. 

On Android 9 and later, Keep Alive also warns when its battery usage is set to **Restricted**, because Android then 
delays or drops the background checks it depends on. The main screen shows 'Monitoring Active But May Be Impaired' 
and its 'Disable App Restrictions' button opens the App Info screen, where battery usage can be set to 
Unrestricted or Optimized. A notification is also shown, at most once a day, while the restriction is in place.


## Why?
Keep Alive was created after separate incidents with colleagues who lived alone and lost consciousness at home.
One was found within 24 hours by a concerned friend doing a welfare check and was saved, 
albeit not unscathed. The other was not discovered for more than 36 hours and sadly succumbed to his 
injuries after several days in the ICU. If they had been found even a few hours sooner, 
things may have turned out differently. I am hoping that this app can help prevent similar tragedies in the future.

## Disclaimer
- Not responsible for SMS or phone call charges incurred by the use of the Keep Alive app
- Keep Alive is not a substitute for professional healthcare or emergency services. Users should always seek
professional advice in situations that require medical attention or emergency services.
- The operation of the Keep Alive app is dependent on the device, software, and network connectivity. 
The developers are not responsible for any failure due to device malfunctions, software incompatibilities, or network issues.

## Donate

[![ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/keepalivedev)

### Bitcoin (BTC)
Address: bc1q756uyj9d4alkqxk5y9t7jex568qzkeekqflryv

### Ethereum (ETH)
Address: 0xacf07027129a18217882eb55d72ab607b27f0feb
