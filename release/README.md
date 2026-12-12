# DaJi 优化版构建产物

基于 [weixiansen574/HybridFileXfer](https://github.com/weixiansen574/HybridFileXfer) 与 [NoNameLeGo/HybridFileXfer](https://github.com/NoNameLeGo/HybridFileXfer) 的二次优化。

## 文件

| 文件 | 平台 | 说明 |
|---|---|---|
| `HybridFileXfer-DaJi-v4.apk` | Android | 手机端，直接安装 |
| `HybridFileXfer-DaJi-v3.jar` | PC | 电脑端，替换原 jar |

## 校验和

```
bf1da4cab3b62f210cfcc1b459aaed823658c9b74ba7ab0c746f5fe2c20dfdcf  HybridFileXfer-DaJi-v4.apk
1f251ae17d6eae3bac5b9c20d6099b6298b783e13c4f63c79fb3fdee994b300d  HybridFileXfer-DaJi-v3.jar
```

## 安装

### 手机端

1. **先卸载原版**（签名不同，无法覆盖安装）
2. 安装 `HybridFileXfer-DaJi-v4.apk`

### 电脑端

```bat
cd /d "你的目录\HybridFileXfer-PC"
copy HybridFileXfer.jar HybridFileXfer.jar.bak
copy /Y HybridFileXfer-DaJi-v3.jar HybridFileXfer.jar
start-by-adb.bat
```

启动看到横幅 `DaJi-2026.12.12-C` 即替换成功。

## ⚠️ 必须同时升级

PC 端 jar 与手机端 APK **协议版本必须一致**（304），只换一边会连不上。

## 版本信息

- 协议版本：304
- PC 构建标识：DaJi-2026.12.12-C
- APK versionName：3.0.0 - beta - DaJi-v3

详见 [更新说明.md](./更新说明.md)。
