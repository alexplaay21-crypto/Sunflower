package com.sunflower.utilityproxy.ui.subscriptions

import android.content.Context
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScanner
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Пункт 9 чек-листа ("QR-сканер"). Сознательно НЕ CameraX + бандленный
 * ML Kit `com.google.mlkit:barcode-scanning` (свой camera preview,
 * запрос CAMERA permission, ручное управление жизненным циклом камеры) —
 * а Google Play Services "code scanner"
 * (`com.google.android.gms:play-services-code-scanner`, подтверждённая
 * версия и API — см. gradle/libs.versions.toml и ARCHITECTURE.md).
 * Сканирование целиком происходит в отдельной Activity самого Play
 * Services — приложению не нужно ни разрешение камеры, ни собственный
 * UI превью. Компромисс: требует Google Play Services на устройстве
 * (для мейнстримного потребительского Android-приложения это разумное
 * допущение) и первый вызов может скачать модуль сканера "на лету", если
 * meta-data в манифесте (com.google.mlkit.vision.DEPENDENCIES=barcode_ui)
 * почему-то не сработала заранее.
 *
 * `GmsBarcodeScanning.getClient(context)` официально принимает обычный
 * `Context` (не обязательно `Activity`) — подтверждено и справочником API
 * (developers.google.com/android/reference/.../GmsBarcodeScanning), и
 * живым примером на Jetpack Compose (`LocalContext.current` передаётся
 * напрямую, без приведения к Activity).
 *
 * `startScan()` возвращает Play Services `Task<Barcode>` — не suspend
 * функцию и не Flow. Оборачиваем в `suspendCancellableCoroutine` вместо
 * добавления отдельной зависимости `kotlinx-coroutines-play-services`
 * ради одного `.await()` — таких мест в проекте больше нет, ещё одна
 * зависимость не окупается.
 *
 * @return сырой текст QR-кода (`barcode.rawValue`) или null при отмене
 * пользователем/ошибке (например, Play Services недоступны на устройстве
 * — честно возвращаем null, а не бросаем необработанное исключение наверх
 * в вызывающий Composable).
 */
suspend fun scanQrCode(context: Context, formats: List<Int> = listOf(Barcode.FORMAT_QR_CODE)): String? {
    val options = GmsBarcodeScannerOptions.Builder()
        .setBarcodeFormats(formats.first(), *formats.drop(1).toIntArray())
        .build()
    val scanner: GmsBarcodeScanner = GmsBarcodeScanning.getClient(context, options)

    return suspendCancellableCoroutine { continuation ->
        scanner.startScan()
            .addOnSuccessListener { barcode -> continuation.resume(barcode.rawValue) }
            .addOnCanceledListener { continuation.resume(null) }
            .addOnFailureListener { continuation.resume(null) }
    }
}
