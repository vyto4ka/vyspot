# R8 configuration for standalone vyspot helper.dex (launched via app_process)

-keep public class com.vyto4ka.vyspot.helper.VyspotShellMain {
    public static void main(java.lang.String[]);
}

-keepclassmembers class * extends android.os.Binder {
    protected boolean onTransact(int, android.os.Parcel, android.os.Parcel, int);
}

-allowaccessmodification
-repackageclasses ''
-overloadaggressively
-dontwarn android.**
