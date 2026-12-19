# app/proguard-rules.pro
# (minify está desligado por padrão; estas regras protegem o app se você ligar.)

# Vosk + JNA (acesso nativo por reflexão)
-keep class com.sun.jna.* { *; }
-keepclassmembers class * extends com.sun.jna.* { public *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**

# Ponte JNI do llama.cpp: nomes chamados pelo código nativo
-keep class com.jarvis.assistant.ai.LlamaBridge { *; }
-keep interface com.jarvis.assistant.ai.TokenCallback { *; }
