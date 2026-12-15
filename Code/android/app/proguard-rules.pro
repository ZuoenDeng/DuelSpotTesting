# JNI 静态注册方法：按类名/方法名绑定，不能被混淆或裁剪
-keep class com.duelspot.stepper.transport.serial.NativeSerialPort { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}