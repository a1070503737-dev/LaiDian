# LaiDian / 来电浮窗 (CallerFloat)

一款轻量、免 Root 的 Android **来电 / 去电悬浮窗号码识别**应用，专为港版 / 海外版三星 One UI 及类原生 Android 设备打造。

## 核心特性
- **来电 + 去电双触发**：基于 Android 原生 `CallScreeningService` + `PHONE_STATE` 双重触发，支持在首页一键开关「去电时也显示浮窗」。
- **毫秒级离线归属地与运营商**：内置全国 50 万+ 手机号段离线库（`phone.dat`）+ 全国固话区号表 + 常用银行/快递/外卖/官方热线黄页，断网也能瞬间显示。
- **在线陌生号码标记识别**：异步查询公开号码标记（诈骗 / 骚扰 / 广告推销 / 中介 / 快递 / 外卖），支持 7 天本地缓存并按风险分级变色。
- **One UI 暗黑风可拖动悬浮窗**：锁屏/通话界面上方显示，不遮挡接听滑动，支持上下自由拖动并记忆位置，挂断后 3 秒自动消失。
- **自定义号码备注 & 模拟测试**：支持手动给号码添加高优先级自定义备注，内置一键模拟浮窗测试。

## 本地构建
需要 JDK 17 与 Android SDK（API 35）：

```bash
./gradlew assembleDebug
# 或使用本机 Gradle 8.10+
gradle assembleDebug
```

输出 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。
