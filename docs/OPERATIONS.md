# 佳期运行手册

## 本地和内测

JDK 21 运行 `java -jar jiaqi-1.0.0.jar`，默认只监听 `127.0.0.1:8080`。在固定、可写的目录启动，H2 文件位于该目录的 `data-store`。退出时按 Ctrl+C。同一份文件数据库只能运行一个实例。

JAR 从进程环境读取变量。`.env` 供 Compose 读取，直接运行 JAR 时请使用终端环境或服务管理器。只设置需要的能力，配置后重启。打开「联网与个性化」查看服务端已配置的项目。配置存在仅代表可以尝试请求。

| 变量 | 含义 |
|---|---|
| `PORT`、`SERVER_ADDRESS` | HTTP 端口和监听地址。直接运行时默认仅本机 |
| `DB_URL`、`DB_USER`、`DB_PASSWORD` | PostgreSQL 的 JDBC 连接串、用户、密码。未指定时使用本地 H2 |
| `COOKIE_SECURE` | 公网 HTTPS 置为 `true`，使用 Secure、HttpOnly、SameSite=Lax 的主机 Cookie |
| `MODEL_URL`、`MODEL_NAME`、`MODEL_KEY` | 完整 HTTPS Chat Completions 地址、模型名与密钥。模型需支持 JSON object 模式 |
| `AMAP_KEY` | 服务端高德 Web 服务 Key，启用周边地点、名称定位与步行路径 |
| `WEATHER_ENABLED` | `true` 启用 Open-Meteo。默认关闭。日最高降水概率达到 60% 时筛掉户外活动。主源限流时暂停一小时，按约会时段整理 [MET Norway](https://api.met.no/) 降水量（[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)），预报有降水时筛选室内。预报缓存只保留在当前进程中 |
| `BRAVE_KEY` | Brave Search 的 Web Search 密钥。由用户明确启用，查询一个重点地点的公开资料 |

[高德地点检索](https://lbs.amap.com/api/webservice/guide/api/search/) · [路径规划](https://lbs.amap.com/api/webservice/guide/api/direction/) · [Open-Meteo](https://open-meteo.com/en/docs) · [Brave Search](https://api-dashboard.search.brave.com/documentation/services/web-search)

## Render 公网体验环境

根目录 `render.yaml` 指向 `feat/jiaqi-date-agent`，手动同步。蓝图只创建新加坡的免费 Web 服务和内网 PostgreSQL，应用根据数据库引用组装 JDBC 地址。部署前核对分支和免费计划，勿将凭据写入 YAML。体验环境空闲后需冷启动，[免费数据库在创建 30 天后到期](https://render.com/docs/free)，提前迁移数据或停用服务。

在 Web 服务环境中按需设置上表中的密钥。DeepSeek 可用 `MODEL_URL=https://api.deepseek.com/chat/completions` 和 `MODEL_NAME=deepseek-flash`。启用后实际提交含偏好的规划，分别查看意图提取与选路记录、步行实测标记、网页来源和天气记录。仅凭 /api/config 无法验收。

按北京时间自然日累计所有访客的外部调用。默认 `MODEL_DAILY_LIMIT=40`、`AMAP_DAILY_LIMIT=240`、`BRAVE_DAILY_LIMIT=40`、`WEATHER_DAILY_LIMIT=200`，一次规划可能多次调用。每次请求前在数据库扣一次，失败也计数，耗尽时采用降级流程。仍应在提供方单独设置费用限额。

## PostgreSQL 与容器

1. 从 `.env.example` 复制 `.env`。生成独立随机数据库密码，按需填入其他服务配置。只在本机 HTTP 验收时将 `COOKIE_SECURE` 改为 `false`。不要将密钥写入源码、构建参数或日志。
2. 在仓库根目录执行以下命令。应用容器以非 root 用户运行，数据库仅在 Compose 网络内可见。

   ```sh
   docker compose config --quiet
   docker compose up --build -d
   docker compose ps
   curl -fsS http://127.0.0.1:8080/actuator/health
   ```
3. 生产入口通过反向代理终止 TLS，只转发到 `127.0.0.1:8080`。主域根路径提供前端和同源 API，禁用响应缓存。使用独立数据库账号，授予应用库必要权限。数据库初始化执行 `schema.sql`，已有数据库变更需先准备迁移和回滚脚本。
4. 首次内测建议只开放给邀请用户，在入口做访问控制、按来源限流和总费用上限。应用每分钟按连接来源限制 240 次请求和 24 次写操作。代理或容器后的来源可能合并，按真实代理拓扑配置可信转发，禁用外部伪造的转发头。不要直接暴露数据库或开发端口。

## 故障处理

- `GET /actuator/health` 用于服务和数据库探活。它不检查第三方密钥。告警要结合失败率、排队时长、外部服务账单和成功案例抽检。Micrometer 内部记录 `jiaqi.planning`、`jiaqi.replans` 和 `jiaqi.estimated`。公网默认仅开放 health，部署监控采集器后再在内网导出指标。
- 任务入库后返回 202。每个实例最多并发 6 个任务，新任务在全库未完成数达到 60 时限流。正常工作者每 650 毫秒领取任务。异常退出后 4 分钟租约到期可重新领取，最多执行 3 次，结果更新比对租约。外部查询可能重复计费。删除任务可阻止结果落库，已经发出的第三方请求不能撤回。
- 任务投递使用客户端 UUID。对同一匿名会话重放相同 ID 返回原任务。网络中断后先看「我的行程」。无可行路线时返回空站点和调整建议，服务异常则显示失败。不同版本保留独立记录。
- 完整行程由会话随机凭证访问。原生客户端与浏览器各自独立，换设备或清掉应用数据后无法恢复。最近 30 天的记录可访问，列表最多显示 40 条，每小时物理清理。分享令牌放在 URL 片段，服务端最多接受 7 天，随行程删除、过期、重发或撤销而失效。任何拿到链接的人都能看邀请页。请避免日志采集 Cookie、分享令牌、请求正文和高德查询字符串。
- 回滚前关闭新任务入口，等待在途任务结束，备份数据库，再切回前一版镜像。数据库备份需加密、限权、设置保留期限并在隔离库验证恢复。`docker compose down` 保留数据卷，日常操作不要带 `-v`。不要把旧 Ktor 服务当作新数据库的兼容版本。

## 对外开放前的验收

- 核实服务域名、HTTPS、Cookie 设置，实测跨设备邀请、撤销、删除和恢复。Web 访客首次进入邀请页需要启用 Cookie。Android 访客可在同一服务的「查看邀请」中粘贴链接。
- 在预发布环境逐一配置真实密钥，检查配额、计费、超时、限流和授权范围。核对地图数据留存、模型数据处理、天气与搜索来源的使用条款及展示要求。根据实际部署地区与数据处理方式完成隐私说明和必要的上线手续。
- 每个片区走查至少一条线路。校核地点、入口、费用、闭馆日、地铁可达性和预约信息。复核模型提示及地点误匹配。用真实用户记录采纳率、换站率、最终出行率和花费偏差。首次运行的自动化结果无法证明这些指标。
- 正式 Android 包使用自己的签名并校验高德包名与签名。实测权限拒绝、地图和小红书跳转。完成日志脱敏审查、真机验收和发布签名前，调试 APK 仅用于开发体验。
