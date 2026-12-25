package dev.breaker.dictation.ui.screen.howitworks

/** The two kinds a picture of the page comes in: the GIF that moves and the PNG that stands still. */
internal enum class PictureKind { GIF, PNG }

/** The kind to show: the GIF only when there is one and the phone's animations are on, else the PNG. */
internal fun pictureKind(hasGif: Boolean, animationsOn: Boolean): PictureKind =
    if (hasGif && animationsOn) PictureKind.GIF else PictureKind.PNG
