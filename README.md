# 佳期 · Jiaqi

两个人都想出门，一个想拍照，一个想喝咖啡。佳期把两个愿望放进同一张时间表，考虑两个人的花费、步行和停留时间。临时下雨、想少走路或只对一站不满意，都能在原计划上改。

<p align="center"><img src="docs/android-home.png" width="265" alt="原生规划表单">　<img src="docs/android-itinerary.png" width="265" alt="原生约会时间线">　<img src="docs/android-history.png" width="265" alt="历史行程"></p>

**[Android 1.1 连接和使用指南](docs/ANDROID.md)** · [桌面 Web 预览](docs/home.png) · [验收记录](docs/VERIFICATION.md)

Android 客户端直接通过 Retrofit 访问同一套 Spring Boot API。生成、修改、历史和邀请都可以在 App 内完成。

## 两分钟体验

安装 JDK 21 与 Maven 3.9，在仓库根目录执行以下命令。

```sh
mvn -f server/pom.xml clean verify
java -jar server/target/jiaqi-1.0.0.jar
```

打开 [本机规划页](http://127.0.0.1:8080/)，默认使用当前目录下的文件数据库。无需注册，也无需模型密钥。

1. 选江汉路、明天 14:00–17:00、双人 160 元。一人选拍照，一人选咖啡。
2. 生成后点「换这一站」，再试「下雨了，改室内」。回到「我的行程」对比每个版本。
3. 生成邀请链接，在本机无痕窗口打开。原浏览器撤销后刷新邀请页。跨设备分享需要对方也能访问的 HTTPS 服务地址。

<p align="center"><img src="docs/mobile.png" width="290" alt="手机规划表单">　<img src="docs/invite.png" width="290" alt="朋友看到的路线邀请"></p>

## 规划器怎样做决定

```mermaid
flowchart LR
  A[两人偏好与硬约束] --> B[意图提取]
  B --> C[天气判断]
  C --> D[候选枚举与排序]
  D --> E[地点与步行复核]
  E -->|不满足约束且未到第 3 轮| D
  E -->|可行| F[可选网页检索]
  E -->|无解| G[试算单项调整]
  F --> H[双人时间表]
  H --> I[换站或调整条件]
  I --> A
```

- **有界规划 Agent** 使用 Java 21、Spring Boot 和 Spring AI Alibaba Graph。模型可选，负责提取活动意图并在最多四条合规候选中进行二次选择。无密钥时走关键词和确定性排序。模型不能增加地点、修改预算、指定工具地址或执行外部操作。
- **约束求解** 按两人偏好各自加分。排除项、活动窗口、预算与每段步行上限先过滤，每次转场加十分钟。高德步行用时超限时把观测值带回下一轮。无解时先试算延长时间、增加预算或更换片区，等待用户选择。
- **数据来源** 内置武汉四个片区的 24 个地点或商圈锚点。高德 Web 服务可补充附近店铺并复核步行。Open-Meteo 用于市级降水预报。Brave Search 返回可点击的公开网页。小红书只打开关键词搜索，不读取笔记，不代登录。
- **任务与隐私** 使用 JDBC 持久化任务，支持幂等提交、超时回收、匿名会话隔离、评价和限时分享。只有勾选后才参考历史评价。分享页使用独立字段集合，隐藏心愿、双方偏好、预算上限和内部检查记录。
- **Android** 保留本地心愿池、刮卡和地图入口。没有高德 Android Key 时只使用本地心愿或武汉灵感。原生端显示实时任务阶段、时间线、站序和改期建议，可用文字修改预算与时段，支持邀请撤销和日历导出。会话凭据使用 Android Keystore 保护，行程记录与本机 Room 心愿池分开。APK 不内置模型密钥。

## 适用边界

首版覆盖江汉路、楚河汉街、光谷广场、东湖听涛四个片区。安排未来 14 天内、08:00–22:00 的 1–6 小时，输出两到三站。起点是第一站，终点是最后一站。预算不含往返交通，时间窗口和价格是编辑估算，不能保证实际营业、预约余量或无障碍通行。地图、模型和检索均可单独关闭。未授权联网时，没有实时查询。

## 工程入口

| 位置 | 用途 |
|---|---|
| [Planner.java](server/src/main/java/me/choicelab/jiaqi/Planner.java) | 图节点、约束、排序和重排 |
| [Tools.java](server/src/main/java/me/choicelab/jiaqi/Tools.java) | 模型、高德、天气、搜索及结果校验 |
| [Catalog.java](server/src/main/java/me/choicelab/jiaqi/Catalog.java) | 编辑地点、预计用时、适合游览时段 |
| [服务端](server/src/main/java/me/choicelab/jiaqi) | API、匿名身份隔离、后台执行器 |
| [Web](server/src/main/resources/static) | 响应式表单、时间线、日历、历史、分享 |
| [Android](app) 和 [共享模块](core) | Jetpack Compose、Room、原生推荐和地图 |
| [旧 Ktor 实验](backend) | 保留供兼容和对照，新服务无需启动它 |
| [运行、配置与发布](docs/OPERATIONS.md) | 服务配置、验收命令、上线前检查、回滚 |
| [测试记录](docs/VERIFICATION.md) | 自动化覆盖与尚未验证的部分 |

Android 开发需 Android SDK 36 和 JDK 21。可在未跟踪的 `local.properties` 中设置 `jiaqi.url=https://你的服务域名` 和受包名、签名限制的 `amap.apiKey`。调试版默认从 Android 模拟器连接 `http://10.0.2.2:8080`。真机可配置 HTTPS 服务，也可用 `adb reverse tcp:8080 tcp:8080` 后在调试版选择「USB 调试」。

```sh
./gradlew :app:testDebugUnitTest :core:domain:test :app:assembleDebug
```

Windows 可使用 `gradlew.bat`。Android 端使用高德 SDK 的 Key 与服务端 Web 服务 Key 分开管理。
