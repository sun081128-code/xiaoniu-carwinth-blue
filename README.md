# xiaoniu-carwinth-blue
更加傻瓜式的操作指引

小牛 NX 风速蓝牙投屏极简版。把手机上的 CarLife 画面通过蓝牙图片投到小牛仪表上，只保留小牛车型功能，界面和操作尽量简单：打开 App 自检，点一次启动，自动连接、授权、投屏。

基于 [LuoJuly/Carwithin_NIU](https://github.com/LuoJuly/Carwithin_NIU) 修改，上游项目为 [xmz28/CarWithin](https://github.com/xmz28/CarWithin)。

## 适用车型与设备

- 车辆：小牛 NX 风速 2025，4.3 寸仪表（蓝牙图片投屏，无热点）
- 投屏参数：345×255 JPEG，最短间隔 300ms，单图 ≤ 9216 字节，约 20 FPS，适合导航画面，不是流畅视频
- 手机：Android 8.0+，需要本机 CarLife 组件（OPPO Car+、小米 CarWith、vivo Jovi 车联或独立百度 CarLife+）
- 实测环境：OPPO Reno14 / Android 17，小牛协议 20

## 功能

- **极简主界面**：一个「启动本机 CarLife」按钮、状态一行、画面预览、设置入口
- **启动自检**：打开 App 自动检查蓝牙开关、蓝牙/定位/通知权限、小牛账户凭据、蓝牙预设、CarLife 组件，缺哪项点一下直达修复
- **一键全自动链路**：点启动后自动扫描连接仪表、开启通知监听、启动车辆授权、绑定蓝牙图片通道并开始连续发送画面，全程不用再点其他按钮（系统录屏确认弹窗除外，Android 14+ 每次新建投屏会话都要确认一次）
- **后台保活**：投屏中切后台不断蓝牙和授权，回来断开会自动重连恢复
- **画面裁切填满**：CarLife 宽屏帧裁切填满 345×255 画布，偏左保留地图，不留黑边
- **诊断日志**：设置里可导出完整日志，方便排查授权和连接问题

## 使用方法

1. 安装 APK，打开 App，按自检提示补齐权限。
2. 在设置里登录小牛账户，选择你的车辆，导入车辆凭据（凭据只保存在本机）。
3. 确认蓝牙预设为「小牛 NX 风速 2025 4.3 寸」，车辆通电、仪表蓝牙开启。
4. 回主界面点「启动本机 CarLife」，确认系统录屏弹窗，等状态变成投屏中，仪表出图。
5. 停止时点停止按钮，释放蓝牙和授权。

注意：投屏时操作在手机上完成，仪表只显示画面。骑行中不要操作手机。

## 构建

用 Android Studio 打开 `android/` 目录，或命令行构建：

```bash
cd android
./gradlew assembleDebug
```

需要 JDK 21 + Android SDK 37。debug 包名带 `.bletest` 后缀，可与正式版共存。

> 说明：本仓库通过文本通道上传，图标、图片等二进制资源和 `gradle-wrapper.jar` 未包含在内。克隆后构建前，请从上游仓库补齐 `android/app/src/main/res/` 下的 png/jpg/webp 文件和 `android/gradle/wrapper/gradle-wrapper.jar`，或用 Android Studio 重新生成 wrapper。

## 目录结构

```text
android/
  app/src/main/java/com/example/carwithin/
    MainActivity.kt          主界面与投屏入口
    SimpleUi.kt              极简界面
    SimpleStartup.kt         启动自检
    NiuBleSection.kt         蓝牙连接与自动授权链路
    NiuLiveAuthorization.kt  车辆授权会话
    NiuLivePhotos.kt         蓝牙图片连续发送
    NiuBlePreview.kt         画面裁切与 JPEG 生成
```

## 致谢与许可证

感谢上游作者 xmz28 和小牛分支作者 LuoJuly。本项目是派生作品，沿用上游的 **GNU Affero General Public License v3.0**，见 [LICENSE](LICENSE)。部分第三方组件保留其原许可证，见 `android/THIRD_PARTY_NOTICES.md`。

本项目与小牛电动、百度 CarLife 无官方关联。车辆凭据、账户信息只保存在你的手机本地，不要把凭据或日志中的敏感信息发给他人。
