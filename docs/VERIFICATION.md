# 验收记录

## 本地验证范围

| 项目 | 结果 | 覆盖 |
|---|---|---|
| Java 21 / Maven | 9 个测试通过 | 72 组组合约束、保留其他站、匿名隔离、幂等、分享投影和到期、超时任务恢复、超大请求与跨站写入 |
| 工具契约 | 包含在上面 9 个中 | 本机模拟 HTTP 服务返回过长步行、模型越界选项、降雨、慢响应及危险链接 |
| Chrome / 真实 PostgreSQL 16 | 通过 | 两个独立会话、桌面和 390px 窄屏、换站、评价、ICS、分享与撤销、室内重排、预算无解、接受试算建议、清空历史 |
| Open-Meteo | 真实请求成功 | 联网时查询武汉市级降水概率；本地接口超时测试验证降级 |
| Android 和共享模块 | 122 个单元测试通过 | 包含 9 个新增规划契约测试，覆盖服务地址、邀请域名、修改解析、时间与预算、权限、日历、安全重试和旧服务响应 |
| Android 模拟器 API 36 | 3 个设备测试通过 | 独立模拟器用户直连 Java 服务，覆盖原生生成、换站、复合中文改条件、重排、评价、生成和撤销邀请、Activity 重建、历史、预算无解与删除、连接失败和恢复 |

没有用生产模型、高德 Web 服务、Brave 密钥或签名 Android 地图 Key 进行实网联调。未完成真实门店逐家核验、真机全流程或公网部署。未在本机执行 Docker 构建。测试中使用独立 PostgreSQL 进程。自动化检测的是输出约束与接口行为，不能证明约会体验或线下通行情况。

## 复现

```sh
mvn -f server/pom.xml clean verify
./gradlew :app:testDebugUnitTest :core:domain:test :app:assembleDebug :backend:build
```

Android 设备测试使用干净的模拟器和专用本地后端。使用默认调试地址 `http://10.0.2.2:8080/`，运行前先启动 JAR。测试会在独立会话下创建、修改并删除测试行程，不能指向生产环境。

```sh
./gradlew :app:connectedDebugAndroidTest
```

[原生测试](../app/src/androidTest/java/com/example/dateapp/planner/NativePlannerTest.kt) 使用 Compose Test 和 Espresso。另通过强制停止应用、冷启动、进入历史页，确认会话能找回刚才创建的两版行程。日历已验证 ICS 序列化内容，尚未在真机导入第三方日历。站序示意经过模拟器测试，配置真实 Key 才能验收高德地图图层。

浏览器测试需要已安装的 Chromium 或 Chrome。下面以两个终端和独立测试数据库为例。使用专用实例，勿指向有真实用户数据的环境。测试会删除它自己创建的浏览器会话下的记录。

```sh
PORT=18742 java -jar server/target/jiaqi-1.0.0.jar
```

```sh
npm install --no-save playwright-core@1.66.1
CHROME="$(which google-chrome)" node e2e/smoke.cjs
```

Windows PowerShell 可以将 `$env:CHROME` 设为浏览器路径，`$env:BASE_URL` 设为本机测试地址。默认测试不依赖天气。需要联网时，启动服务前设置 `WEATHER_ENABLED=true`，测试进程设置 `LIVE=1`。天气会改变实际行程，雨天可能不满足固定验收样例的预设。

服务端测试位于 [src/test](../server/src/test/java/me/choicelab/jiaqi)，浏览器脚本位于 [smoke.cjs](../e2e/smoke.cjs)。
