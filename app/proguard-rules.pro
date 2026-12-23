-keep class dev.spectralog.fft.** { *; }
-keep class dev.spectralog.core.** { *; }
# JLargeArrays (a JTransforms dependency) references the desktop-only Cleaner class;
# the small in-memory transforms used here never touch the large-array path.
-dontwarn sun.misc.Cleaner
