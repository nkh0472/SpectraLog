# The JNI bridge (dev.spectralog.fft.PffftNative) is looked up by native symbol
# names; keep it and the Kotlin wrapper intact when the app is minified.
-keep class dev.spectralog.fft.** { *; }

# JNI bridge for the native band-power kernel.
-keep class dev.spectralog.bands.** { *; }
