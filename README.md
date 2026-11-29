# FotoAyna

PC'deki fotoğraf klasörünü projektörde (Nebula Cosmos 4K SE / Google TV) ve PC'de
aynı anda gösterir. Hangi cihazda değişiklik yapılırsa yapılsın gerçek klasör
değişir, diğer taraf ~3 saniye içinde kendini yeniler.

## PC kapalıyken
Projektör tüm fotoğrafların 4K kopyasını kendi hafızasında tutar; PC kapalıyken de
her şey görünür ve düzenlenebilir. PC kapalıyken yapılan değişiklikler (silme,
döndürme, taşıma, albüm işlemleri) sıraya alınır ve PC açılınca otomatik uygulanır.
Sol üstteki nokta: yeşil = PC'ye bağlı, turuncu = PC kapalı (kayıtlı kopya).
Uygulama kapalıyken de PC açıksa ~15 dakikada bir arka planda eşitler.

## Nasıl çalışır
- **PC (FotoAyna.exe):** Seçtiğin klasörü yerel ağda yayınlar. PC'de tarayıcıda
  `http://localhost:8765` açılır.
- **Projektör (FotoAyna-TV.apk):** PC'yi Wi-Fi'da kendisi bulur ve aynı arayüzü açar.
- Albümler = klasördeki alt klasörler. Windows Gezgini'nde yaptığın değişiklik de anında görünür.
- Silinenler `.fotoayna\cop` içindeki **Çöp kutusu**na gider, uygulamadan geri alınabilir.

## Kurulum
1. GitHub > Actions > son çalışma > **FotoAyna-PC-exe** ve **FotoAyna-TV-apk**'yı indir.
2. PC'de `FotoAyna.exe`'yi aç, fotoğraf klasörünü seç. Windows güvenlik duvarı sorarsa
   **Özel ağlar**a izin ver.
3. APK'yı projektöre yükle (Downloader / Send Files to TV ile), FotoAyna'yı aç.
   Otomatik bulamazsa PC penceresinde yazan adresi gir.

## Kumanda
- Yön tuşları: gezin · OK: aç
- Fotoğrafta ◀ ▶: önceki/sonraki · OK: menü (döndür, taşı, slayt, sil)
- Geri: menüyü/fotoğrafı kapat · Slaytta herhangi bir tuş: durdur

## İpuçları
- Klasörü değiştirmek: `FotoAyna.exe --klasor-sec`
- PC açılınca otomatik başlasın: `Win+R` > `shell:startup` klasörüne FotoAyna.exe'nin
  kısayolunu koy (hedefin sonuna ` --tarayici-acma` ekleyebilirsin).
