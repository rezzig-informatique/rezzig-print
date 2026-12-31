# طابعة رزيق / Rezzig Print

**بديل مجاني لـ NokoPrint: اطبع من هاتفك الأندرويد. / A free alternative to NokoPrint: print from your Android phone.**

**[تحميل APK / Download](https://github.com/rezzig-informatique/rezzig-print/releases/latest)**

تطبيق أندرويد مجاني للطباعة من الهاتف عبر كابل USB OTG، أو عبر الواي فاي من خلال نظام الطباعة في أندرويد.
بدون إعلانات وبدون حساب. من رزيق للإعلام الآلي، برهوم، المسيلة.

A free Android app for printing from your phone over USB OTG, or over Wi-Fi through Android's print system.

## الطابعات / Printers

**نسخة تجريبية: لم يتم التحقق من كل الطابعات المذكورة. / Beta: not yet verified on every printer listed.**

| الطابعة / Printer | الحالة / Status |
|---|---|
| Kyocera FS-1040, FS-1041 (USB) | تعريف مضمّن / driver included, output checked by decoding it |
| Epson EcoTank L-series, e.g. L3250 (USB) | تعريف مضمّن / driver included, output checked by decoding it |
| Canon PIXMA G series, e.g. G3410 / G3010 (USB) | تعريف مضمّن / driver included |
| Canon LBP6000 / 6018 (USB) | تجريبي / experimental, output not checked |
| IPP-over-USB printers, Samsung ML-2160 | from Free Print |
| Wi-Fi printers (Mopria / maker print service) | via Android's print dialog |
| Canon MF3010, LBP6020, LBP6030 | **غير مدعومة / not supported** |

## Credits and licence

GPL-3.0 (see LICENSE). Based on [Free Print](https://github.com/Crescentric-Labs/freeprint) by Crescentric (GPL-3.0).
Drivers in `app/src/main/cpp/drivers`:
- Kyocera: [rastertokpsl-re](https://github.com/sv99/rastertokpsl-re) (Apache-2.0), with jbigkit (GPL-2.0+).
- Canon CAPT: [captdriver](https://github.com/mounaiban/captdriver), LBP6000 fork [muxoc](https://github.com/muxoc/captdriver-lbp6000) (GPL-3.0).
- Epson: [ESC/P-R driver](https://github.com/vmartins/epson-inkjet-printer-escpr) by Seiko Epson (GPL-2.0+).
- Canon PIXMA: [canon-universal-driver](https://github.com/noble6/canon-universal-driver) by noble6 (GPL-3.0-or-later).
- libusb (LGPL-2.1+).

This project is not endorsed by Canon, Epson or Kyocera. Modified for Android in 2026.
