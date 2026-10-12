package it.michele.diapason

import android.app.Application
import android.content.Context
import it.michele.diapason.data.AppLanguage

class DiapasonApp : Application() {
    // On Android 12 and older the language chosen in the app is applied here (13+ does it itself).
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))
}
