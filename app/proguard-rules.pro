# R8 pro release build. Knihovny (Compose, Ktor, OkHttp, SQLDelight, WorkManager, Play services)
# si vlastní pravidla nesou; tady jen doplňky.

# Čitelné stack trace v hlášení pádů z Play Console (mapping.txt se nahrává k verzi).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Ktor / OkHttp odkazují na volitelné třídy, které na Androidu nejsou.
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
