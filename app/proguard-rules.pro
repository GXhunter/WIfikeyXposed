# Xposed Module Entry & Hooker Rules (libxposed api is compileOnly)
-keep public class com.ty.wifikeyxposed.MainHook {
    public <init>();
}
-keep public class * extends io.github.libxposed.api.XposedModule {
    public <init>(...);
    public void onModuleLoaded(io.github.libxposed.api.XposedModuleInterface$ModuleLoadedParam);
    public void onPackageReady(io.github.libxposed.api.XposedModuleInterface$PackageReadyParam);
}
-keep class * implements io.github.libxposed.api.XposedInterface$Hooker {
    public java.lang.Object intercept(io.github.libxposed.api.XposedInterface$Chain);
}

# Keep launcher icon resources referenced by keep.xml
-keepclassmembers class **.R$mipmap {
    <fields>;
}
-keepclassmembers class **.R$drawable {
    <fields>;
}
