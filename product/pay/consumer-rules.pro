# WalletConnect Pay consumer rules.
#
# The uniffi bindings (uniffi.yttrium_wcpay) call into the native library through JNA, which
# finds classes, methods and fields by reflection. These rules keep them, but only when the app
# actually uses Pay: if WalletConnectPay is removed by R8 (the app never calls Pay), the rules
# don't apply and R8 can remove the bindings and JNA too.

-keepattributes *Annotation*

-if class com.walletconnect.pay.WalletConnectPay
-keep class uniffi.yttrium_wcpay.** { *; }

-if class com.walletconnect.pay.WalletConnectPay
-keep class com.sun.jna.** { *; }

-if class com.walletconnect.pay.WalletConnectPay
-keepclassmembers class * extends com.sun.jna.** { *; }

-dontwarn uniffi.yttrium_wcpay.**
-dontwarn com.sun.jna.**
-dontwarn java.awt.**
