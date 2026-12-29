# 影梦 DreamSpace

一款 Android 影音聚合 App（原生 Kotlin），液态玻璃风界面，悬浮胶囊底部导航，
选中底色像墨滴一样拉伸相连。

- 包名：`com.dreamspace.app`
- 当前版本：5.24.9（versionCode 69）
- minSdk 24 / targetSdk 33 / compileSdk 36
- 技术栈：Kotlin、AndroidX、Material、Media3、Glide、OkHttp、Coroutines

## 功能

- 首页 / 影库 / 搜索 / 我的 四个入口，悬浮玻璃胶囊底栏
- 底部导航动效：10 墨滴相连（液桥拉伸收拢）+ 活泼性格弹跳 + 入场错峰 + 墨滴呼吸
  （见 `BOTTOM_NAV_CHANGELOG.md`）

## 构建

用 Android Studio 打开本目录即可，或命令行：

```bash
./gradlew assembleRelease
```

> 注：本仓库未包含 `gradle/wrapper/gradle-wrapper.jar` 与 PNG 图标资源
> （通过 API 推送时二进制文件受限）。用 Android Studio 打开会自动补齐
> wrapper；启动图标为自适应图标（`mipmap-anydpi-v26`），低版本有 XML 回退。

## 签名

Release 签名从环境变量读取，不写死在仓库里：

- 把自己的 `signing.jks` 放在项目根目录（已被 `.gitignore` 排除）
- 设置环境变量 `SIGNING_STORE_PASSWORD`、`SIGNING_KEY_ALIAS`、`SIGNING_KEY_PASSWORD`

没有签名文件时也能构建，只是产出未签名包。

## 协议

MIT，见 [LICENSE](LICENSE)。
