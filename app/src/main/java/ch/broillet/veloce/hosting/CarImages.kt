package ch.broillet.veloce.hosting

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.ContextThemeWrapper
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.toBitmap

internal fun carImageContext(context: Context, packageName: String): Context {
    val configuration = Configuration(context.resources.configuration).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
    }
    val app = context.packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
    val resources = context.createPackageContext(packageName, 0).createConfigurationContext(configuration)
    val theme = app.metaData?.getInt("androidx.car.app.theme", 0)?.takeIf { it != 0 }
        ?: app.theme.takeIf { it != 0 } ?: android.R.style.Theme_Material
    return ContextThemeWrapper(resources, theme)
}

internal fun loadCarImage(context: Context, icon: CarIcon, packageName: String, tinted: Boolean): Bitmap? {
    val drawable = if (icon.type == CarIcon.TYPE_APP_ICON) context.packageManager.getApplicationIcon(packageName)
        else icon.icon?.loadDrawable(context) ?: return null
    drawable.mutate()
    drawable.state = intArrayOf(android.R.attr.state_enabled)
    drawable.jumpToCurrentState()
    if (tinted) drawable.setTint(android.graphics.Color.WHITE)
    val bitmap = drawable.toBitmap(96, 96)
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return bitmap.takeIf { pixels.any { pixel -> android.graphics.Color.alpha(pixel) > 0 } }
}
