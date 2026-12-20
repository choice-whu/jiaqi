# 验收记录

## 本地验证范围

| 项目 | 结果 | 覆盖 |
|---|---|---|
| Java 21 / Maven | 9 个测试通过 | 72 组组合约束、保留其他站、匿名隔离、幂等、分享投影和到期、超时任务恢复、超大请求与跨站写入 |
| 工具契约 | 包含在上面 9 个中 | 本机模拟 HTTP 服务返回过长步行、模型越界选项、降雨、慢响应及危险链接 |
| Chrome / 真实 PostgreSQL 16 | 通过 | 两个独立会话、桌面和 390px 窄屏、换站、评价、ICS、分享与撤销、室内重排、预算无解、接受试算建议、清空历史 |
| Open-Meteo | 真实请求成功 | 联网时查询武汉市级降水概率；本地接口超时测试验证降级 |
| Android 和共享模块 | 113 个测试通过 | Gradle 调试包构建，原有 Kotlin 模块测试，旧 Ktor 模块构建 |
| Android 模拟器 API 36 | 部分流程通过 | 全新测试用户冷启动、查看规划地址弹窗、本地灵感卡、餐厅与玩乐切换 |

没有用生产模型、高德 Web 服务、Brave 密钥或签名 Android 地图 Key 进行实网联调。未完成真实门店逐家核验、真机全流程或公网部署。未在本机执行 Docker 构建。测试中使用独立 PostgreSQL 进程。自动化检测的是输出约束与接口行为，不能证明约会体验或线下通行情况。

## 复现

```sh
mvn -f server/pom.xml clean verify
./gradlew :app:testDebugUnitTest :core:domain:test :app:assembleDebug :backend:build
```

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
