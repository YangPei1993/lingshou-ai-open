# Shizuku 按类名在独立进程里反射构造用户服务（VirtualScreen 传入 VirtualDisplayUserService::class.java.name）。
-keep class com.lingshou.ai.VirtualDisplayUserService { <init>(...); }
-keep class com.lingshou.ai.IVirtualDisplayService { *; }
-keep class com.lingshou.ai.IVirtualDisplayService$* { *; }

# 保留源码文件名与行号，崩溃堆栈可用 mapping.txt 还原；不改变任何策略行为。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
