package it.michele.diapason.audio.separation

import androidx.annotation.StringRes

/** A failure the user should read about: the message is a string resource, shown in their language. */
class UserFacingException(@StringRes val messageRes: Int, vararg val args: Any) : Exception()
