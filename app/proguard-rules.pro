# R8 keep 规则（v1.8.1 起 release 启用；新增反射/JS 桥时先补 keep 规则并在真机回归登录与小组件）
#
# 项目里有两个 @JavascriptInterface 桥（森空岛 HxSkland、库街区 HxKuro），只允许官方域名加载；
# 设备指纹走 evaluateJavascript 回调，小组件用显式 RemoteViews id。规则保持最小。

# WebView 里的求值与回调入口，别被裁掉
-keepclassmembers class * extends android.webkit.WebViewClient {
    public *;
}

# JS Bridge 的方法名要原样暴露给网页
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# 设备指纹 SDK 的注入脚本与 WebView 流程
-keep class com.heybox.checkin.device.** { *; }

# 小组件 Provider 由系统按类名实例化
-keep class com.heybox.checkin.widget.*Provider { *; }

# 历史记录存的是手写 JSON key，字段名保留，防止以后换序列化库时踩坑
-keepclassmembers class com.heybox.checkin.data.RunRecord {
    <fields>;
}

-keepattributes Signature

# SnakeYAML 2.6 的 TypeDescription / PropertySubstitute 在静态初始化里调用
# Class.getPackage().getName()；release 经 R8 重命名进默认包后 getPackage() 返回 null，
# 首次解析配方 YAML（粘贴导入、试运行、Agent 的 PUT_RECIPE）会 ExceptionInInitializerError 闪退。
# 保留这两个类的全限定名（含包名）即可避免。
-keepnames class org.yaml.snakeyaml.TypeDescription
-keepnames class org.yaml.snakeyaml.introspector.PropertySubstitute

# QuickJS JNI：native 方法按类名/方法名解析符号，release 不能重命名或裁掉
-keep class com.heybox.checkin.core.script.QuickJsSession { *; }

# QuickJS 宿主回调按方法名从 JNI 查找，接口与实现类名/方法名都保留
-keep class com.heybox.checkin.core.script.QuickJsHost { *; }
-keep class com.heybox.checkin.core.script.ScriptHost { *; }
