# 用药管家 · Android

个人用药和就医管理应用。当前交付为简体中文交互原型，支持 Android 8.0 及以上系统。

## 可以试用的流程

| 页面 | 操作 |
| --- | --- |
| 今天 | 查看下一次用药、今日任务、低库存及就医事项。确认实际用量，延后、跳过、补记或撤销。 |
| 药品 | 设置提醒时间、重复日和疗程。查看库存，盘点、配药入库，以及查询服药记录和库存流水。 |
| 就医 | 新建就诊、记录医嘱、管理复诊与取药事项。可从系统选择器导入多张图片或多段录音，预览、缩放图片和播放录音。 |
| 设置 | 调整默认延后时长，发送应用内测试提醒，切换空白数据或示例数据。 |

首次打开会创建示例数据。服药按实际用量扣库存，编辑记录只应用差额，撤销恢复相应数量。配药提醒与入库分开，确认入库后才增加库存。

原型以应用进程内的数据为准。重启应用会恢复示例数据，导入内容暂存在应用私有缓存中。系统通知、精确闹钟、重启后重新调度和麦克风采集留待本地可用版。点击「开始演示录音」会模拟录制界面，结束后附上内置示例音频。请使用示例资料试用。

## 云端构建 APK

推送到 `main`、向 `main` 发起 Pull Request，或在 GitHub 的 **Actions → Build Android APK** 手动运行。工作流会执行单元测试、Android Lint 和调试包构建。构建成功后，在对应运行页面的 **Artifacts** 下载 `medicine-care-debug`，解压后在 Android 手机上安装 `app-debug.apk`。

调试包用于原型试用。开始录入需要长期保存的资料前，使用固定应用 ID、签名和递增版本号的正式试用包。签名文件由维护者单独保管。

## 本地开发

使用 Android Studio 打开仓库，或安装 JDK 17、Android SDK Platform 35、Build Tools 35.0.0 并运行：

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。界面使用 Kotlin、Jetpack Compose 和 Material 3，状态由 ViewModel 管理。服药、库存及就医规则集中在 `CareState.kt`，可独立运行单元测试。

后续阶段会接入 Room、DataStore、真实录音和 Android 系统提醒。长辈模式计划与完整模式共用记录，为修改用药计划、删除附件等操作增加本机解锁。
